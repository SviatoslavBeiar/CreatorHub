package com.creatorhub.billing.payment;

import com.creatorhub.billing.connect.StripeConnectSettings;
import com.creatorhub.billing.payment.RecurringInvoiceStripe.InvoiceObservation;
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

    RecurringInvoiceStore(JdbcClient jdbc, StripeConnectSettings identity) {
        this.jdbc = jdbc;
        this.identity = identity;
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

    boolean recorded(Membership membership, String providerInvoice) {
        return jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM stripe_invoices WHERE subscription_id = :subscription
                      AND platform_account_id = :platform AND environment='sandbox' AND stripe_invoice_id = :invoice)
                """).param("subscription", membership.id()).param("platform", identity.platformAccountId())
                .param("invoice", providerInvoice).query(Boolean.class).single();
    }

    @Transactional
    void reconcile(Membership membership, InvoiceObservation invoice, Instant observedAt, boolean coverageEligible) {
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
            return;
        }
        var payment = invoice.proof().payment();
        if ("subscription_create".equals(invoice.reason())) {
            if (!sameInitialPayment(membership.id(), payment)) {
                throw PaymentProblems.mismatch();
            }
        } else {
            writeRenewal(invoiceId, membership.checkout(), payment, observedAt);
        }
        if (coverageEligible && invoice.period() != null && invoice.proof().unadjusted()) {
            writePeriod(membership.id(), invoiceId, invoice.period(), observedAt);
        }
    }

    private boolean sameInitialPayment(UUID membership, PaymentEvidence.Payment payment) {
        return jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM stripe_initial_payments WHERE subscription_id = :subscription
                    AND environment='sandbox' AND platform_account_id = :platform AND stripe_invoice_id = :invoice
                    AND stripe_invoice_payment_id = :invoicePayment AND stripe_payment_intent_id = :intent
                    AND stripe_charge_id = :charge)
                """).param("subscription", membership).param("platform", identity.platformAccountId())
                .param("invoice", payment.invoiceId()).param("invoicePayment", payment.invoicePaymentId())
                .param("intent", payment.intentId()).param("charge", payment.chargeId()).query(Boolean.class).single();
    }

    private void writeRenewal(UUID invoice, PaymentStore.Attempt checkout, PaymentEvidence.Payment payment, Instant now) {
        String scope = identity.platformAccountId();
        if (jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM stripe_initial_payments WHERE environment='sandbox' AND platform_account_id = :platform
                  AND (stripe_invoice_payment_id = :provider OR stripe_payment_intent_id = :intent OR stripe_charge_id = :charge))
                """).param("platform", scope).param("provider", payment.invoicePaymentId()).param("intent", payment.intentId())
                .param("charge", payment.chargeId()).query(Boolean.class).single()) {
            throw PaymentProblems.mismatch();
        }
        jdbc.sql("""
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
        boolean matches = jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM stripe_recurring_payments WHERE environment='sandbox' AND platform_account_id = :platform
                    AND stripe_invoice_payment_id = :provider AND invoice_id = :invoice AND stripe_payment_intent_id = :intent
                    AND stripe_charge_id = :charge AND amount_minor = :amount AND currency = :currency)
                """).param("platform", scope).param("provider", payment.invoicePaymentId()).param("invoice", invoice)
                .param("intent", payment.intentId()).param("charge", payment.chargeId())
                .param("amount", checkout.amount()).param("currency", checkout.currency())
                .query(Boolean.class).single();
        if (!matches) {
            throw PaymentProblems.mismatch();
        }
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
}
