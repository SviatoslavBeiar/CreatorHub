package com.creatorhub.billing.webhook;

import com.creatorhub.billing.connect.ConnectReconciliation;
import com.creatorhub.shared.exception.ApiProblem;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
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
class StripeWebhookInbox {
    private static final Logger LOG = LoggerFactory.getLogger(StripeWebhookInbox.class);

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final ConnectReconciliation reconciliation;
    private final Clock clock;

    StripeWebhookInbox(JdbcClient jdbc, PlatformTransactionManager transactions, ConnectReconciliation reconciliation,
                       Clock clock) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactions);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.reconciliation = reconciliation;
        this.clock = clock;
    }

    void handle(String platform, String eventId, String eventType, String stripeAccount) {
        // Commit the inbox row before contacting Stripe. Redelivery resumes any incomplete work.
        transaction.executeWithoutResult(ignored -> jdbc.sql("""
                INSERT INTO stripe_webhook_events (id, environment, platform_account_id, stripe_event_id,
                                                   event_type, stripe_account_id, status, received_at)
                VALUES (:id, 'sandbox', :platform, :eventId, :eventType, :account, 'RECEIVED', :now)
                ON CONFLICT (environment, platform_account_id, stripe_event_id) DO NOTHING
                """)
                .param("id", UUID.randomUUID()).param("platform", platform).param("eventId", eventId)
                .param("eventType", eventType).param("account", stripeAccount).param("now", timestamp()).update());

        if (!Boolean.TRUE.equals(transaction.execute(ignored -> process(platform, eventId)))) {
            throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "stripe_webhook_retry",
                    "The Connect event could not be processed yet.", Duration.ofSeconds(2));
        }
    }

    private boolean process(String platform, String eventId) {
        var claim = jdbc.sql("""
                SELECT id, event_type, stripe_account_id, status FROM stripe_webhook_events
                WHERE environment = 'sandbox' AND platform_account_id = :platform AND stripe_event_id = :eventId
                FOR UPDATE SKIP LOCKED
                """).param("platform", platform).param("eventId", eventId)
                .query((row, ignored) -> new Delivery(row.getObject("id", UUID.class), row.getString("event_type"),
                        row.getString("stripe_account_id"), row.getString("status"))).optional();
        if (claim.isEmpty()) {
            // A concurrent delivery may still roll back, so ask Stripe to retry.
            return false;
        }
        Delivery delivery = claim.get();
        if ("PROCESSED".equals(delivery.status()) || "IGNORED".equals(delivery.status())) {
            return true;
        }
        Timestamp started = timestamp();
        try {
            boolean known = reconciliation.reconcile(delivery.account(),
                    "account.application.deauthorized".equals(delivery.type()));
            jdbc.sql("""
                    UPDATE stripe_webhook_events
                    SET status = :result, attempts = attempts + 1, last_attempt_at = :started,
                        processed_at = :completed, last_failure = NULL
                    WHERE id = :id
                    """).param("result", known ? "PROCESSED" : "IGNORED").param("started", started)
                    .param("completed", timestamp()).param("id", delivery.id()).update();
            return true;
        } catch (ApiProblem ex) {
            LOG.warn("Stripe Connect reconciliation requires retry for inbox entry {} ({})", delivery.id(), ex.code());
            jdbc.sql("""
                    UPDATE stripe_webhook_events
                    SET status = 'FAILED', attempts = attempts + 1, last_attempt_at = :started,
                        last_failure = 'reconciliation_failed'
                    WHERE id = :id
                    """).param("started", started).param("id", delivery.id()).update();
            return false;
        }
    }

    private Timestamp timestamp() {
        return Timestamp.from(clock.instant());
    }

    private record Delivery(UUID id, String type, String account, String status) { }
}
