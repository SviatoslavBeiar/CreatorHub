package com.creatorhub.billing.payment;

import com.creatorhub.billing.connect.StripeConnectSettings;
import com.creatorhub.shared.outbox.DomainOutbox;
import com.creatorhub.shared.outbox.DomainOutbox.Kind;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class PaymentStore {
    private static final String SCOPED = """
            SELECT cs.* FROM checkout_sessions cs WHERE cs.environment = 'sandbox' AND cs.platform_account_id = :platform
            """;
    private final JdbcClient jdbc;
    private final StripeConnectSettings connect;
    private final DomainOutbox outbox;

    PaymentStore(JdbcClient jdbc, StripeConnectSettings connect, DomainOutbox outbox) {
        this.jdbc = jdbc;
        this.connect = connect;
        this.outbox = outbox;
    }

    Optional<Attempt> find(UUID id) {
        return lookup(" AND cs.id = :selected", id);
    }

    Optional<Attempt> findSession(String session) {
        return lookup(" AND cs.stripe_session_id = :selected", session);
    }

    Optional<Attempt> findSubscription(String subscription) {
        return lookup("""
                 AND cs.id = (SELECT sub.checkout_id FROM stripe_subscriptions sub
                    WHERE sub.environment = 'sandbox' AND sub.platform_account_id = :platform
                      AND sub.stripe_subscription_id = :selected)
                """, subscription);
    }

    boolean confirmedInvoice(UUID checkout, String invoice) {
        return jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM stripe_initial_payments pay JOIN stripe_subscriptions sub ON sub.id = pay.subscription_id
                    WHERE sub.checkout_id = :checkout AND pay.environment = 'sandbox'
                      AND pay.platform_account_id = :platform AND pay.stripe_invoice_id = :invoice)
                """).param("checkout", checkout).param("platform", connect.platformAccountId()).param("invoice", invoice)
                .query(Boolean.class).single();
    }

    private Optional<Attempt> lookup(String query, Object selected) {
        return jdbc.sql(SCOPED + query).param("platform", connect.platformAccountId()).param("selected", selected)
                .query(PaymentStore::attempt).optional();
    }

    void reconcile(Attempt seen, PaymentEvidence evidence, Instant observedAt) {
        Attempt current = lookup(" AND cs.id = :selected FOR UPDATE", seen.id()).orElseThrow(PaymentProblems::notFound);
        if (current.sessionId() != null && !current.sessionId().equals(evidence.sessionId())) {
            throw PaymentProblems.mismatch();
        }
        if ("PAYMENT_CONFIRMED".equals(current.status())) {
            // A later failure, expiration, or concurrent unpaid read cannot regress settled financial history.
            return;
        }
        if (("EXPIRED".equals(current.status()) || "FAILED".equals(current.status()))
                && !current.status().equals(evidence.status())) {
            if (evidence.payment() != null) {
                throw PaymentProblems.mismatch();
            }
            return;
        }
        if ("OPEN".equals(evidence.status()) && ("PROCESSING".equals(current.status())
                || "REQUIRES_RECONCILIATION".equals(current.status()))) {
            return;
        }
        var subscription = evidence.subscription();
        String subscriptionStatus = null;
        if (subscription != null) {
            StoredSubscription saved = writeSubscription(current, evidence, observedAt);
            subscriptionStatus = saved.status();
            if (evidence.payment() != null) {
                writePayment(current, saved.id(), evidence.payment(), evidence.providerTestClock(), observedAt);
                if (Boolean.FALSE.equals(evidence.providerTestClock())) {
                    recordInitialPayment(current.id(), saved.id(), evidence.payment().paidAt());
                }
            }
        }
        jdbc.sql("""
                UPDATE checkout_sessions
                   SET stripe_session_id = :session, status = :status, expires_at = :expires,
                       paid_at = :paid, subscription_status = coalesce(:subscriptionStatus, subscription_status),
                       updated_at = GREATEST(updated_at, :updated)
                 WHERE id = :id AND environment = 'sandbox' AND platform_account_id = :platform
                """).param("session", evidence.sessionId()).param("status", evidence.status())
                .param("expires", utc(evidence.expiresAt()))
                .param("paid", evidence.payment() == null ? null : utc(evidence.payment().paidAt()))
                .param("subscriptionStatus", subscriptionStatus)
                .param("updated", utc(observedAt)).param("id", current.id()).param("platform", connect.platformAccountId()).update();
    }

    private StoredSubscription writeSubscription(Attempt checkout, PaymentEvidence evidence, Instant observedAt) {
        return jdbc.sql("""
                INSERT INTO stripe_subscriptions (id, checkout_id, environment, platform_account_id, stripe_subscription_id,
                    provider_status, initial_payment_status, created_at, last_synced_at)
                VALUES (:id, :checkout, 'sandbox', :platform, :subscription, :providerStatus, :initialStatus, :now, :now)
                ON CONFLICT (checkout_id) DO UPDATE SET
                    provider_status = CASE WHEN stripe_subscriptions.last_synced_at <= EXCLUDED.last_synced_at
                        THEN EXCLUDED.provider_status ELSE stripe_subscriptions.provider_status END,
                    initial_payment_status = EXCLUDED.initial_payment_status,
                    last_synced_at = GREATEST(stripe_subscriptions.last_synced_at, EXCLUDED.last_synced_at)
                WHERE stripe_subscriptions.stripe_subscription_id = EXCLUDED.stripe_subscription_id
                    AND stripe_subscriptions.platform_account_id = EXCLUDED.platform_account_id
                RETURNING id, provider_status
                """).param("id", UUID.randomUUID()).param("checkout", checkout.id()).param("platform", connect.platformAccountId())
                .param("subscription", evidence.subscription().id()).param("providerStatus", evidence.subscription().status())
                .param("initialStatus", evidence.payment() != null ? "CONFIRMED" : "FAILED".equals(evidence.status()) ? "FAILED" : "PENDING")
                .param("now", utc(observedAt)).query((row, ignored) -> new StoredSubscription(row.getObject("id", UUID.class),
                        row.getString("provider_status"))).optional().orElseThrow(PaymentProblems::mismatch);
    }

    private void writePayment(Attempt checkout, UUID subscription, PaymentEvidence.Payment payment, Boolean providerTestClock,
                              Instant recordedAt) {
        jdbc.sql("""
                INSERT INTO stripe_initial_payments (id, subscription_id, environment, platform_account_id, stripe_invoice_id,
                    stripe_invoice_payment_id, stripe_payment_intent_id, stripe_charge_id, stripe_transfer_id,
                    stripe_application_fee_id, amount_minor, currency, application_fee_minor, paid_at, created_at)
                VALUES (:id, :subscription, 'sandbox', :platform, :invoice, :invoicePayment, :intent, :charge, :transfer,
                        :applicationFee, :amount, :currency, :applicationFeeMinor, :paid, :recorded)
                """).param("id", UUID.randomUUID()).param("subscription", subscription).param("platform", connect.platformAccountId())
                .param("invoice", payment.invoiceId()).param("invoicePayment", payment.invoicePaymentId()).param("intent", payment.intentId())
                .param("charge", payment.chargeId()).param("transfer", payment.transferId()).param("applicationFee", payment.applicationFeeId())
                .param("amount", checkout.amount()).param("currency", checkout.currency()).param("applicationFeeMinor", payment.applicationFeeMinor())
                .param("paid", utc(payment.paidAt())).param("recorded", utc(recordedAt)).update();
        // Preserve the phase's initial ledger record. Provider reconciliation fills the service period later.
        jdbc.sql("""
                INSERT INTO stripe_invoices (id, subscription_id, environment, platform_account_id, stripe_invoice_id,
                    status, billing_reason, currency, amount_due_minor, amount_paid_minor, amount_remaining_minor,
                    payment_state, paid_at, last_synced_at, provider_test_clock)
                VALUES (:id, :subscription, 'sandbox', :platform, :invoice, 'paid', 'subscription_create',
                    :currency, :amount, :amount, 0, 'PAID', :paid, :recorded, :testClock)
                """).param("id", UUID.randomUUID()).param("subscription", subscription).param("platform", connect.platformAccountId())
                .param("invoice", payment.invoiceId()).param("amount", checkout.amount()).param("currency", checkout.currency())
                .param("paid", utc(payment.paidAt())).param("recorded", utc(recordedAt))
                .param("testClock", providerTestClock).update();
    }

    private void recordInitialPayment(UUID checkout, UUID subscription, Instant paidAt) {
        var recipient = jdbc.sql("""
                select c.subscriber_user_id, p.user_id as creator_user_id
                from checkout_sessions c join creator_profiles p on p.id = c.creator_id where c.id = :checkout
                """).param("checkout", checkout).query((row, ignored) -> new PaymentRecipient(
                        row.getObject("subscriber_user_id", UUID.class), row.getObject("creator_user_id", UUID.class))).single();
        outbox.append(Kind.PAYMENT_SUCCEEDED, subscription, null, null, recipient.subscriber(), subscription.toString(), paidAt);
        outbox.append(Kind.MEMBERSHIP_STARTED, subscription, null, null, recipient.creator(), subscription.toString(), paidAt);
    }

    void flagMismatch(Attempt attempt, Instant now) {
        jdbc.sql("""
                UPDATE checkout_sessions SET status = 'REQUIRES_RECONCILIATION', updated_at = GREATEST(updated_at, :updated)
                 WHERE id = :id AND environment = 'sandbox' AND platform_account_id = :platform
                   AND status IN ('CREATING', 'OPEN', 'PROCESSING')
                """).param("updated", utc(now)).param("id", attempt.id()).param("platform", connect.platformAccountId()).update();
    }

    private static OffsetDateTime utc(Instant time) {
        return OffsetDateTime.ofInstant(time, ZoneOffset.UTC);
    }

    private static Attempt attempt(ResultSet row, int ignored) throws SQLException {
        return new Attempt(row.getObject("id", UUID.class), row.getString("status"), row.getString("stripe_customer_id"),
                row.getString("stripe_price_id"), row.getString("destination_account_id"), row.getString("stripe_session_id"),
                row.getLong("amount_minor"), row.getString("currency"), row.getString("billing_interval"), row.getBigDecimal("fee_percent"));
    }

    record Attempt(UUID id, String status, String customer, String price, String destination, String sessionId,
                   long amount, String currency, String interval, BigDecimal feePercent) { }

    private record StoredSubscription(UUID id, String status) { }
    private record PaymentRecipient(UUID subscriber, UUID creator) { }
}
