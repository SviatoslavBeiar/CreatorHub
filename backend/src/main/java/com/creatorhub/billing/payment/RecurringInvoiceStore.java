package com.creatorhub.billing.payment;

import com.creatorhub.billing.connect.StripeConnectSettings;
import com.creatorhub.billing.payment.RecurringInvoiceStripe.InvoiceObservation;
import com.creatorhub.shared.outbox.DomainOutbox;
import com.creatorhub.shared.outbox.DomainOutbox.Kind;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class RecurringInvoiceStore {
    private final JdbcClient jdbc;
    private final StripeConnectSettings identity;
    private final DomainOutbox outbox;

    RecurringInvoiceStore(JdbcClient jdbc, StripeConnectSettings identity, DomainOutbox outbox) {
        this.jdbc = jdbc;
        this.identity = identity;
        this.outbox = outbox;
    }

    Optional<Membership> membership(PaymentStore.Attempt checkout) {
        return jdbc.sql("""
                SELECT id, stripe_subscription_id, stripe_subscription_item_id, latest_invoice_id FROM stripe_subscriptions
                WHERE checkout_id = :checkout AND environment = 'sandbox' AND platform_account_id = :platform
                """).param("checkout", checkout.id()).param("platform", identity.platformAccountId())
                .query((row, ignored) -> new Membership(row.getObject("id", UUID.class), row.getString("stripe_subscription_id"),
                        row.getString("stripe_subscription_item_id"), row.getString("latest_invoice_id"), checkout)).optional();
    }

    List<UUID> reconcileAfter(Instant retryBefore, int limit) {
        return jdbc.sql("""
                SELECT s.checkout_id FROM stripe_subscriptions s
                WHERE s.environment = 'sandbox' AND s.platform_account_id = :platform
                  AND (s.lifecycle_attempted_at IS NULL OR s.lifecycle_attempted_at < :before)
                  AND (s.lifecycle_synced_at IS NULL OR s.reconciliation_status <> 'SYNCED'
                       OR s.provider_status NOT IN ('canceled', 'incomplete_expired')
                       OR EXISTS (SELECT 1 FROM stripe_invoices i WHERE i.subscription_id = s.id
                                       AND (i.payment_state IN ('PENDING','FAILED','UNVERIFIED')
                                           OR (i.status='paid' AND i.period_start IS NULL
                                               AND i.billing_reason='subscription_create'))))
                ORDER BY s.lifecycle_attempted_at NULLS FIRST, s.id LIMIT :limit
                """).param("platform", identity.platformAccountId()).param("before", utc(retryBefore)).param("limit", limit)
                .query(UUID.class).list();
    }

    List<String> invoicesToCheck(Membership membership, int limit) {
        return jdbc.sql("""
                SELECT i.stripe_invoice_id FROM stripe_invoices i
                WHERE i.subscription_id = :subscription AND i.environment='sandbox' AND i.platform_account_id = :platform
                  AND (i.payment_state IN ('PENDING', 'FAILED', 'UNVERIFIED')
                       OR (i.status='paid' AND i.period_start IS NULL AND i.billing_reason='subscription_create'))
                  AND i.status <> 'void'
                ORDER BY i.last_synced_at NULLS FIRST, i.id LIMIT :limit
                """).param("subscription", membership.id()).param("platform", identity.platformAccountId())
                .param("limit", limit).query(String.class).list();
    }

    List<String> coveringInvoices(Membership membership, Instant now) {
        return jdbc.sql("""
                SELECT i.stripe_invoice_id FROM stripe_paid_periods p
                JOIN stripe_invoices i ON i.id = p.invoice_id AND i.subscription_id = p.subscription_id
                WHERE p.subscription_id = :subscription AND i.environment='sandbox' AND i.platform_account_id = :platform
                  AND p.period_start <= :now AND :now < p.period_end
                ORDER BY i.financial_verified_at NULLS FIRST, i.id LIMIT 2
                """).param("subscription", membership.id()).param("platform", identity.platformAccountId())
                .param("now", utc(now)).query(String.class).list();
    }

    List<AdjustmentTarget> adjustmentTargets(String objectId) {
        boolean charge = objectId.startsWith("ch_");
        String identityColumn = charge ? "stripe_charge_id" : "stripe_transfer_id";
        // The column comes from the fixed identifiers above. Webhook object values are bound separately.
        return jdbc.sql(("""
                SELECT s.checkout_id, target.stripe_invoice_id FROM (
                    SELECT p.subscription_id, p.stripe_invoice_id FROM stripe_initial_payments p
                    WHERE p.environment='sandbox' AND p.platform_account_id = :platform AND p.%s = :object
                    UNION
                    SELECT i.subscription_id, i.stripe_invoice_id FROM stripe_recurring_payments p
                    JOIN stripe_invoices i ON i.id = p.invoice_id AND i.environment = p.environment
                        AND i.platform_account_id = p.platform_account_id
                    WHERE p.environment='sandbox' AND p.platform_account_id = :platform AND p.%s = :object
                ) target JOIN stripe_subscriptions s ON s.id = target.subscription_id
                WHERE s.environment='sandbox' AND s.platform_account_id = :platform
                ORDER BY s.checkout_id, target.stripe_invoice_id LIMIT 2
                """).formatted(identityColumn, identityColumn))
                .param("platform", identity.platformAccountId()).param("object", objectId)
                .query((row, ignored) -> new AdjustmentTarget(row.getObject("checkout_id", UUID.class), row.getString("stripe_invoice_id")))
                .list();
    }

    void flagConflict(Membership membership, String invoiceId, Instant observedAt) {
        jdbc.sql("""
                UPDATE stripe_invoices SET financial_validity = 'CONFLICT', financial_verified_at = :now
                WHERE subscription_id = :subscription AND stripe_invoice_id = :invoice AND environment='sandbox'
                  AND platform_account_id = :platform AND (financial_verified_at IS NULL OR financial_verified_at <= :now)
                """).param("subscription", membership.id()).param("invoice", invoiceId)
                .param("platform", identity.platformAccountId()).param("now", utc(observedAt)).update();
    }

    boolean recorded(Membership membership, String providerInvoice) {
        return jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM stripe_invoices WHERE subscription_id = :subscription
                      AND platform_account_id = :platform AND environment='sandbox' AND stripe_invoice_id = :invoice)
                """).param("subscription", membership.id()).param("platform", identity.platformAccountId())
                .param("invoice", providerInvoice).query(Boolean.class).single();
    }

    @Transactional
    void reconcile(Membership membership, InvoiceObservation invoice, Instant observedAt, boolean coverageEligible) {
        // A membership lock orders the previous invoice observation with two concurrent first deliveries.
        jdbc.sql("SELECT id FROM stripe_subscriptions WHERE id = :id FOR UPDATE").param("id", membership.id())
                .query(UUID.class).optional().orElseThrow(PaymentProblems::mismatch);
        var previous = jdbc.sql("""
                SELECT payment_state, provider_test_clock FROM stripe_invoices
                WHERE subscription_id = :subscription AND environment = 'sandbox' AND platform_account_id = :platform
                  AND stripe_invoice_id = :invoice
                """).param("subscription", membership.id()).param("platform", identity.platformAccountId())
                .param("invoice", invoice.id()).query((row, ignored) -> new PreviousInvoice(row.getString("payment_state"),
                        row.getObject("provider_test_clock", Boolean.class))).optional().orElse(null);
        UUID invoiceId = jdbc.sql("""
                INSERT INTO stripe_invoices (id, subscription_id, environment, platform_account_id, stripe_invoice_id,
                    status, billing_reason, currency, amount_due_minor, amount_paid_minor, amount_remaining_minor,
                    payment_state, period_start, period_end, created_at, paid_at, next_payment_attempt, last_synced_at)
                VALUES (:id, :subscription, 'sandbox', :platform, :invoice, :status, :reason, :currency, :due, :paid,
                    :remaining, :paymentState, :start, :end, :created, :paidAt, :next, :now)
                ON CONFLICT (environment, platform_account_id, stripe_invoice_id) DO UPDATE SET
                    status = EXCLUDED.status, billing_reason = EXCLUDED.billing_reason, currency = EXCLUDED.currency,
                    amount_due_minor = EXCLUDED.amount_due_minor, amount_paid_minor = EXCLUDED.amount_paid_minor,
                    amount_remaining_minor = EXCLUDED.amount_remaining_minor, payment_state = EXCLUDED.payment_state,
                    period_start = COALESCE(EXCLUDED.period_start, stripe_invoices.period_start),
                    period_end = COALESCE(EXCLUDED.period_end, stripe_invoices.period_end),
                    created_at = COALESCE(stripe_invoices.created_at, EXCLUDED.created_at),
                    paid_at = COALESCE(stripe_invoices.paid_at, EXCLUDED.paid_at),
                    next_payment_attempt = EXCLUDED.next_payment_attempt, last_synced_at = EXCLUDED.last_synced_at
                WHERE stripe_invoices.subscription_id = EXCLUDED.subscription_id
                  AND (stripe_invoices.last_synced_at IS NULL OR stripe_invoices.last_synced_at <= EXCLUDED.last_synced_at)
                  AND (stripe_invoices.status <> 'paid' OR EXCLUDED.status = 'paid')
                  AND (stripe_invoices.payment_state <> 'PAID' OR EXCLUDED.payment_state = 'PAID')
                RETURNING id
                """).param("id", UUID.randomUUID()).param("subscription", membership.id())
                .param("platform", identity.platformAccountId()).param("invoice", invoice.id()).param("status", invoice.status())
                .param("reason", invoice.reason()).param("currency", invoice.currency().toUpperCase(Locale.ROOT))
                .param("due", invoice.due()).param("paid", invoice.paid()).param("remaining", invoice.remaining())
                .param("paymentState", invoice.paymentState()).param("start", invoice.period() == null ? null : utc(invoice.period().start()))
                .param("end", invoice.period() == null ? null : utc(invoice.period().end()))
                .param("created", utc(invoice.createdAt())).param("paidAt", utc(invoice.paidAt()))
                .param("next", utc(invoice.nextAttemptAt())).param("now", utc(observedAt)).query(UUID.class).optional().orElse(null);
        if (invoiceId == null) {
            UUID actual = jdbc.sql("""
                    SELECT subscription_id FROM stripe_invoices WHERE environment='sandbox' AND platform_account_id = :platform
                        AND stripe_invoice_id = :invoice
                    """).param("platform", identity.platformAccountId()).param("invoice", invoice.id()).query(UUID.class).single();
            if (!membership.id().equals(actual)) {
                throw PaymentProblems.mismatch();
            }
            return;
        }
        if (invoice.proof() == null) {
            if (ordinaryRenewal(membership, invoice, previous) && "FAILED".equals(invoice.paymentState())
                    && (previous == null || !"FAILED".equals(previous.paymentState()))) {
                recordRenewal(Kind.PAYMENT_FAILED, membership, invoiceId, observedAt);
            }
            return;
        }
        var payment = invoice.proof().payment();
        boolean inserted = false;
        if ("subscription_create".equals(invoice.reason())) {
            if (!confirmInitialPayment(membership, payment)) {
                throw PaymentProblems.mismatch();
            }
        } else {
            inserted = writeRenewal(invoiceId, membership.checkout(), payment, observedAt);
        }
        updateFinancialValidity(invoiceId, invoice, observedAt);
        if (coverageEligible && invoice.period() != null && invoice.proof().validity().eligible()) {
            writePeriod(membership.id(), invoiceId, invoice.period(), observedAt);
        }
        if (inserted && ordinaryRenewal(membership, invoice, previous) && invoice.proof().validity().eligible()) {
            var kind = previous != null && "FAILED".equals(previous.paymentState())
                    ? Kind.PAYMENT_RECOVERED : Kind.MEMBERSHIP_RENEWED;
            recordRenewal(kind, membership, invoiceId, payment.paidAt());
        }
    }

    private static boolean ordinaryRenewal(Membership membership, InvoiceObservation invoice, PreviousInvoice previous) {
        return Boolean.FALSE.equals(invoice.providerTestClock()) && (previous == null || !Boolean.TRUE.equals(previous.testClock()))
                && "subscription_cycle".equals(invoice.reason()) && invoice.period() != null
                && membership.checkout().currency().equalsIgnoreCase(invoice.currency()) && membership.checkout().amount() == invoice.due();
    }

    private void recordRenewal(Kind kind, Membership membership, UUID invoice, Instant at) {
        UUID subscriber = jdbc.sql("SELECT subscriber_user_id FROM checkout_sessions WHERE id = :checkout")
                .param("checkout", membership.checkout().id()).query(UUID.class).single();
        outbox.append(kind, membership.id(), null, invoice, subscriber, invoice.toString(), at);
    }

    private void updateFinancialValidity(UUID invoiceId, InvoiceObservation invoice, Instant observedAt) {
        jdbc.sql("""
                UPDATE stripe_invoices SET financial_validity = :validity, financial_verified_at = :now,
                    provider_test_clock = CASE WHEN provider_test_clock IS TRUE THEN true ELSE :testClock END
                WHERE id = :invoice AND (financial_verified_at IS NULL OR financial_verified_at <= :now)
                """).param("validity", invoice.proof().validity().name()).param("now", utc(observedAt))
                .param("testClock", invoice.providerTestClock()).param("invoice", invoiceId).update();
    }

    private boolean confirmInitialPayment(Membership membership, PaymentEvidence.Payment payment) {
        return jdbc.sql("""
                UPDATE stripe_initial_payments SET stripe_transfer_id = COALESCE(stripe_transfer_id, :transfer)
                WHERE subscription_id = :subscription
                    AND environment='sandbox' AND platform_account_id = :platform AND stripe_invoice_id = :invoice
                    AND stripe_invoice_payment_id = :invoicePayment AND stripe_payment_intent_id = :intent
                    AND stripe_charge_id = :charge AND amount_minor = :amount AND currency = :currency
                    AND (stripe_transfer_id IS NULL OR CAST(:transfer AS varchar) IS NULL OR stripe_transfer_id = :transfer)
                """).param("subscription", membership.id()).param("platform", identity.platformAccountId())
                .param("invoice", payment.invoiceId()).param("invoicePayment", payment.invoicePaymentId())
                .param("intent", payment.intentId()).param("charge", payment.chargeId()).param("transfer", payment.transferId())
                .param("amount", membership.checkout().amount()).param("currency", membership.checkout().currency()).update() == 1;
    }

    private boolean writeRenewal(UUID invoice, PaymentStore.Attempt checkout, PaymentEvidence.Payment payment, Instant now) {
        String scope = identity.platformAccountId();
        if (jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM stripe_initial_payments WHERE environment='sandbox' AND platform_account_id = :platform
                  AND (stripe_invoice_payment_id = :provider OR stripe_payment_intent_id = :intent OR stripe_charge_id = :charge))
                  OR EXISTS(SELECT 1 FROM stripe_recurring_payments WHERE invoice_id = :invoice
                    AND stripe_invoice_payment_id <> :provider)
                """).param("platform", scope).param("provider", payment.invoicePaymentId()).param("intent", payment.intentId())
                .param("charge", payment.chargeId()).param("invoice", invoice).query(Boolean.class).single()) {
            throw PaymentProblems.mismatch();
        }
        int inserted = jdbc.sql("""
                INSERT INTO stripe_recurring_payments (id, invoice_id, environment, platform_account_id,
                    stripe_invoice_payment_id, stripe_payment_intent_id, stripe_charge_id, stripe_transfer_id,
                    stripe_application_fee_id, amount_minor, currency, application_fee_minor, paid_at, created_at)
                VALUES (:id, :invoice, 'sandbox', :platform, :provider, :intent, :charge, :transfer, :fee,
                    :amount, :currency, :feeAmount, :paid, :created)
                ON CONFLICT (environment, platform_account_id, stripe_invoice_payment_id) DO NOTHING
                """).param("id", UUID.randomUUID()).param("invoice", invoice).param("platform", scope)
                .param("provider", payment.invoicePaymentId()).param("intent", payment.intentId()).param("charge", payment.chargeId())
                .param("transfer", payment.transferId()).param("fee", payment.applicationFeeId())
                .param("amount", checkout.amount()).param("currency", checkout.currency()).param("feeAmount", payment.applicationFeeMinor())
                .param("paid", utc(payment.paidAt())).param("created", utc(now)).update();
        // The invoice and its payment can publish different paid timestamps for the same charge.
        // Keep the first recorded timestamp and use financial identities to check replays.
        int matches = jdbc.sql("""
                UPDATE stripe_recurring_payments SET stripe_transfer_id = COALESCE(stripe_transfer_id, :transfer)
                WHERE environment='sandbox' AND platform_account_id = :platform
                    AND stripe_invoice_payment_id = :provider AND invoice_id = :invoice AND stripe_payment_intent_id = :intent
                    AND stripe_charge_id = :charge AND amount_minor = :amount AND currency = :currency
                    AND (stripe_transfer_id IS NULL OR CAST(:transfer AS varchar) IS NULL OR stripe_transfer_id = :transfer)
                """).param("platform", scope).param("provider", payment.invoicePaymentId()).param("invoice", invoice)
                .param("intent", payment.intentId()).param("charge", payment.chargeId()).param("transfer", payment.transferId())
                .param("amount", checkout.amount()).param("currency", checkout.currency())
                .update();
        if (matches != 1) {
            throw PaymentProblems.mismatch();
        }
        return inserted == 1;
    }

    private void writePeriod(UUID membership, UUID invoice, RecurringInvoiceStripe.ServicePeriod period, Instant now) {
        jdbc.sql("""
                INSERT INTO stripe_paid_periods (invoice_id, subscription_id, period_start, period_end, verified_at)
                VALUES (:invoice, :subscription, :start, :end, :now)
                ON CONFLICT (invoice_id) DO NOTHING
                """).param("invoice", invoice).param("subscription", membership).param("start", utc(period.start()))
                .param("end", utc(period.end())).param("now", utc(now)).update();
        boolean matches = jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM stripe_paid_periods WHERE invoice_id = :invoice AND subscription_id = :subscription
                    AND period_start = :start AND period_end = :end)
                """).param("invoice", invoice).param("subscription", membership).param("start", utc(period.start()))
                .param("end", utc(period.end())).query(Boolean.class).single();
        if (!matches) {
            throw PaymentProblems.mismatch();
        }
    }

    private static OffsetDateTime utc(Instant time) {
        return time == null ? null : OffsetDateTime.ofInstant(time, ZoneOffset.UTC);
    }

    record Membership(UUID id, String providerId, String providerItemId, String latestInvoice, PaymentStore.Attempt checkout) { }
    record AdjustmentTarget(UUID checkout, String invoice) { }
    private record PreviousInvoice(String paymentState, Boolean testClock) { }
}
