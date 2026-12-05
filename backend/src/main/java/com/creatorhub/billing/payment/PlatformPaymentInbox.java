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
    private static final Set<String> DONE = Set.of("PROCESSED", "IGNORED", "DEFERRED");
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

        // The event claim lasts for the bounded provider read, but the financial write locks only its checkout row.
        if (!Boolean.TRUE.equals(transaction.execute(status -> process(platform, event.id())))) {
            throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "stripe_webhook_retry", "The billing event can be retried.", Duration.ofSeconds(2));
        }
    }

    private boolean process(String platform, String eventId) {
        var claim = jdbc.sql("""
                SELECT id, status, event_type, stripe_object_id, checkout_hint, subscription_hint, initial_invoice
                FROM stripe_platform_webhook_events
                WHERE environment = 'sandbox' AND platform_account_id = :platform AND stripe_event_id = :event
                FOR UPDATE SKIP LOCKED
                """).param("platform", platform).param("event", eventId).query((row, ignored) -> new Delivery(
                        row.getObject("id", UUID.class), row.getString("status"),
                        new PaymentEvidence.Event(eventId, row.getString("event_type"), row.getString("stripe_object_id"),
                                row.getObject("checkout_hint", UUID.class), row.getString("subscription_hint"), row.getBoolean("initial_invoice")))).optional();
        if (claim.isEmpty()) {
            return false;
        }
        Delivery delivery = claim.get();
        if (DONE.contains(delivery.status())) {
            return true;
        }
        OffsetDateTime started = timestamp();
        String disposition;
        String failure = null;
        try {
            disposition = reconciliation.processPlatformEvent(delivery.event());
        } catch (ApiProblem error) {
            disposition = "FAILED";
            failure = error.code();
            LOG.warn("Stripe billing delivery requires retry (inbox={}, reason={})", delivery.id(), failure);
        }
        jdbc.sql("""
                UPDATE stripe_platform_webhook_events
                SET status = :status, attempts = attempts + 1, last_attempt_at = :started,
                    processed_at = :completed, last_failure = :failure
                WHERE id = :id
                """).param("status", disposition).param("started", started).param("completed", failure == null ? timestamp() : null)
                .param("failure", failure).param("id", delivery.id()).update();
        return failure == null;
    }

    private OffsetDateTime timestamp() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private record Delivery(UUID id, String status, PaymentEvidence.Event event) { }
}
