package com.creatorhub.billing.payment;

import com.creatorhub.shared.exception.ApiProblem;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class PlatformPaymentInbox {
    private static final Logger LOG = LoggerFactory.getLogger(PlatformPaymentInbox.class);
    private static final Set<String> DONE = Set.of("PROCESSED", "IGNORED");
    private static final Duration LEASE = Duration.ofMinutes(2);
    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final BillingReconciliation reconciliation;
    private final Clock clock;

    PlatformPaymentInbox(JdbcClient jdbc, PlatformTransactionManager transactions, BillingReconciliation reconciliation, Clock clock) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactions);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.reconciliation = reconciliation;
        this.clock = clock;
    }

    void handle(String platform, PaymentEvidence.Event event) {
        transaction.executeWithoutResult(status -> jdbc.sql("""
                INSERT INTO stripe_platform_webhook_events (id, environment, platform_account_id, stripe_event_id,
                    event_type, stripe_object_id, checkout_hint, subscription_hint, initial_invoice, status, received_at)
                VALUES (:id, 'sandbox', :platform, :eventId, :type, :object, :checkout, :subscription, :initial, 'RECEIVED', :now)
                ON CONFLICT (environment, platform_account_id, stripe_event_id) DO NOTHING
                """).param("id", UUID.randomUUID()).param("platform", platform).param("eventId", event.id())
                .param("type", event.type()).param("object", event.objectId()).param("checkout", event.checkoutHint())
                .param("subscription", event.subscriptionHint()).param("initial", event.initialInvoice()).param("now", timestamp()).update());

        if (!process(platform, event.id())) {
            throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "stripe_webhook_retry", "The billing event can be retried.", Duration.ofSeconds(2));
        }
    }

    void recover(String platform, int batchSize) {
        var candidates = jdbc.sql("""
                SELECT stripe_event_id FROM stripe_platform_webhook_events
                WHERE environment='sandbox' AND platform_account_id = :platform AND status IN ('RECEIVED','FAILED','DEFERRED')
                  AND (claim_until IS NULL OR claim_until <= :now)
                  AND (status = 'DEFERRED' OR attempts < 8 AND (last_attempt_at IS NULL
                       OR last_attempt_at + make_interval(secs => LEAST(1800, 15 * (1 << LEAST(attempts, 7)))) <= :now))
                ORDER BY received_at, id LIMIT :limit
                """).param("platform", platform).param("now", timestamp()).param("limit", batchSize).query(String.class).list();
        candidates.forEach(event -> process(platform, event));
    }

    private boolean process(String platform, String eventId) {
        UUID claimId = UUID.randomUUID();
        OffsetDateTime started = timestamp();
        var claim = transaction.execute(status -> jdbc.sql("""
                UPDATE stripe_platform_webhook_events SET claim_id = :claim, claim_until = :until
                WHERE environment = 'sandbox' AND platform_account_id = :platform AND stripe_event_id = :event
                  AND status NOT IN ('PROCESSED','IGNORED') AND (claim_until IS NULL OR claim_until <= :now)
                RETURNING id, event_type, stripe_object_id, checkout_hint, subscription_hint, initial_invoice
                """).param("claim", claimId).param("until", started.plus(LEASE)).param("now", started)
                .param("platform", platform).param("event", eventId).query((row, ignored) -> new Delivery(
                        row.getObject("id", UUID.class), new PaymentEvidence.Event(eventId, row.getString("event_type"),
                                row.getString("stripe_object_id"), row.getObject("checkout_hint", UUID.class),
                                row.getString("subscription_hint"), row.getBoolean("initial_invoice")))).optional());
        if (claim.isEmpty()) {
            return jdbc.sql("""
                    SELECT status FROM stripe_platform_webhook_events WHERE environment='sandbox'
                        AND platform_account_id = :platform AND stripe_event_id = :event
                    """).param("platform", platform).param("event", eventId).query(String.class).optional()
                    .filter(DONE::contains).isPresent();
        }
        Delivery delivery = claim.get();
        String disposition;
        String failure = null;
        try {
            disposition = reconciliation.processPlatformEvent(delivery.event());
        } catch (ApiProblem error) {
            disposition = "FAILED";
            failure = error.code();
            LOG.warn("Stripe billing delivery requires retry (inbox={}, reason={})", delivery.id(), failure);
        }
        String finalDisposition = disposition;
        String finalFailure = failure;
        Integer completed = transaction.execute(status -> jdbc.sql("""
                UPDATE stripe_platform_webhook_events
                SET status = :status, attempts = attempts + 1, last_attempt_at = :started,
                    processed_at = :completed, last_failure = :failure, claim_id = NULL, claim_until = NULL
                WHERE id = :id AND claim_id = :claim
                """).param("status", finalDisposition).param("started", started)
                .param("completed", finalFailure == null ? timestamp() : null).param("failure", finalFailure)
                .param("id", delivery.id()).param("claim", claimId).update());
        return failure == null && Integer.valueOf(1).equals(completed);
    }

    private OffsetDateTime timestamp() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private record Delivery(UUID id, PaymentEvidence.Event event) { }
}
