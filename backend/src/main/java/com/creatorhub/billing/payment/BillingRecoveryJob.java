package com.creatorhub.billing.payment;

import com.creatorhub.billing.checkout.StripeCheckoutSettings;
import com.creatorhub.billing.connect.ConnectReconciliation;
import com.creatorhub.billing.connect.StripeConnectSettings;
import com.creatorhub.billing.subscription.SubscriptionLifecycle;
import com.creatorhub.shared.exception.ApiProblem;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class BillingRecoveryJob {
    private static final Logger LOG = LoggerFactory.getLogger(BillingRecoveryJob.class);
    private final PlatformPaymentInbox inbox;
    private final RecurringInvoiceStore invoices;
    private final RecurringBillingReconciliation recurring;
    private final SubscriptionLifecycle lifecycle;
    private final ConnectReconciliation connect;
    private final StripeCheckoutSettings config;
    private final StripeConnectSettings identity;
    private final JdbcClient jdbc;
    private final Clock clock;
    private final boolean enabled;
    private final Duration staleAfter;
    private final int batchSize;

    BillingRecoveryJob(PlatformPaymentInbox inbox, RecurringInvoiceStore invoices, RecurringBillingReconciliation recurring,
                       SubscriptionLifecycle lifecycle, ConnectReconciliation connect, StripeCheckoutSettings config,
                       StripeConnectSettings identity,
                       JdbcClient jdbc, Clock clock,
                       @Value("${creatorhub.stripe.reconciliation.enabled:false}") boolean enabled,
                       @Value("${creatorhub.stripe.reconciliation.stale-after:15m}") Duration staleAfter,
                       @Value("${creatorhub.stripe.reconciliation.batch-size:3}") int batchSize) {
        this.inbox = inbox;
        this.invoices = invoices;
        this.recurring = recurring;
        this.lifecycle = lifecycle;
        this.connect = connect;
        this.config = config;
        this.identity = identity;
        this.jdbc = jdbc;
        this.clock = clock;
        this.enabled = enabled;
        if (staleAfter.compareTo(Duration.ofMinutes(1)) < 0 || batchSize < 1 || batchSize > 10) {
            throw new IllegalArgumentException("Invalid Stripe reconciliation configuration.");
        }
        this.staleAfter = staleAfter;
        this.batchSize = batchSize;
    }

    @Scheduled(initialDelayString = "${creatorhub.stripe.reconciliation.interval:1m}",
            fixedDelayString = "${creatorhub.stripe.reconciliation.interval:1m}")
    void reconcile() {
        if (!enabled || !config.enabled() || !identity.enabled()) {
            return;
        }
        inbox.recover(identity.platformAccountId(), batchSize);
        for (UUID operation : pendingMutations()) {
            try {
                lifecycle.recoverPending(operation);
            } catch (ApiProblem problem) {
                LOG.warn("Stripe mutation remains pending (operation={}, reason={})", operation, problem.code());
            }
        }
        for (UUID checkout : invoices.reconcileAfter(clock.instant().minus(staleAfter), batchSize)) {
            try {
                recurring.sweep(checkout);
            } catch (ApiProblem problem) {
                LOG.warn("Stripe billing reconciliation remains pending (checkout={}, reason={})", checkout, problem.code());
            }
        }
        connect.refreshDueCheckoutDestinations(batchSize);
    }

    private List<UUID> pendingMutations() {
        OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        return jdbc.sql("""
                SELECT operation.id FROM stripe_subscription_operations operation
                JOIN stripe_subscriptions s ON s.id = operation.subscription_id
                WHERE s.environment='sandbox' AND s.platform_account_id = :platform AND operation.status = 'PENDING'
                  AND (operation.lease_until IS NULL OR operation.lease_until <= :now)
                  AND operation.updated_at < :before
                ORDER BY operation.updated_at, operation.id LIMIT :limit
                """).param("platform", identity.platformAccountId()).param("now", now).param("before", now.minusMinutes(1))
                .param("limit", batchSize).query(UUID.class).list();
    }
}
