package com.creatorhub.billing.entitlement;

import com.creatorhub.billing.checkout.StripeCheckoutSettings;
import com.creatorhub.billing.connect.StripeConnectSettings;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Local, request-time paid coverage. Visibility and session checks remain with the content boundary. */
@Service
public class PaidMembershipEntitlements {
    private static final Duration FRESHNESS = Duration.ofHours(1);
    private static final String QUALIFYING_FROM = """
                FROM checkout_sessions c
                JOIN users u ON u.id = c.subscriber_user_id
                JOIN stripe_subscriptions s ON s.checkout_id = c.id AND s.environment = c.environment
                    AND s.platform_account_id = c.platform_account_id
                JOIN stripe_customers customer ON customer.user_id = c.subscriber_user_id
                    AND customer.platform_account_id = c.platform_account_id AND customer.environment = c.environment
                    AND customer.stripe_customer_id = c.stripe_customer_id
                JOIN tier_prices price ON price.id = c.tier_price_id AND price.tier_id = c.tier_id
                    AND price.creator_id = c.creator_id AND price.amount_minor = c.amount_minor
                    AND price.currency = c.currency AND price.billing_interval = c.billing_interval
                JOIN stripe_prices provider_price ON provider_price.tier_price_id = price.id
                    AND provider_price.tier_id = c.tier_id AND provider_price.platform_account_id = c.platform_account_id
                    AND provider_price.environment = c.environment AND provider_price.stripe_price_id = c.stripe_price_id
                    AND provider_price.amount_minor = c.amount_minor AND provider_price.currency = c.currency
                    AND provider_price.billing_interval = c.billing_interval
                JOIN stripe_paid_periods p ON p.subscription_id = s.id
                JOIN stripe_invoices i ON i.id = p.invoice_id AND i.subscription_id = s.id
                    AND i.platform_account_id = s.platform_account_id AND i.environment = s.environment
                JOIN LATERAL (
                    SELECT facts.*, count(*) OVER () AS payment_count FROM (
                        SELECT amount_minor, currency, stripe_charge_id, stripe_transfer_id
                        FROM stripe_initial_payments
                        WHERE i.billing_reason = 'subscription_create' AND subscription_id = s.id
                          AND platform_account_id = i.platform_account_id AND environment = i.environment
                          AND stripe_invoice_id = i.stripe_invoice_id
                        UNION ALL
                        SELECT amount_minor, currency, stripe_charge_id, stripe_transfer_id
                        FROM stripe_recurring_payments
                        WHERE i.billing_reason = 'subscription_cycle' AND invoice_id = i.id
                          AND platform_account_id = i.platform_account_id AND environment = i.environment
                    ) facts
                ) payment ON payment.payment_count = 1 AND payment.amount_minor = c.amount_minor AND payment.currency = c.currency
                    AND payment.stripe_transfer_id IS NOT NULL
                WHERE %s
                  AND c.environment = 'sandbox' AND c.platform_account_id = :platform
                  AND (u.status = 'ACTIVE' OR u.status = 'SUSPENDED' AND u.suspended_until <= :at)
                  AND c.status = 'PAYMENT_CONFIRMED' AND c.purchase_released_at IS NULL
                  AND s.stripe_subscription_item_id IS NOT NULL
                  AND s.initial_payment_status = 'CONFIRMED' AND s.provider_status IN ('active','past_due')
                  AND s.reconciliation_status IN ('SYNCED','UNAVAILABLE')
                  AND s.lifecycle_synced_at > :freshAfter AND s.lifecycle_synced_at <= :at
                  AND (s.ended_at IS NULL OR :at < s.ended_at)
                  AND (s.cancel_at IS NULL OR :at < s.cancel_at)
                  AND (NOT s.cancel_at_period_end OR :at < COALESCE(s.cancel_at, s.billing_period_end))
                  AND p.period_start <= :at AND :at < p.period_end AND p.verified_at <= :at
                  AND i.period_start = p.period_start AND i.period_end = p.period_end
                  AND i.status = 'paid' AND i.payment_state = 'PAID' AND i.currency = c.currency
                  AND i.amount_paid_minor = c.amount_minor AND i.amount_remaining_minor = 0
                  AND i.paid_at <= :at AND i.provider_test_clock = false
                  AND i.financial_validity IN ('VALID','PARTIALLY_REFUNDED')
                  AND i.financial_verified_at > :freshAfter AND i.financial_verified_at <= :at
                  AND NOT EXISTS (
                    SELECT 1 FROM stripe_platform_webhook_events e
                    WHERE e.platform_account_id = i.platform_account_id AND e.environment = i.environment
                      AND e.stripe_object_id IN (payment.stripe_charge_id, payment.stripe_transfer_id)
                      AND e.status IN ('RECEIVED','FAILED','DEFERRED') AND e.event_type IN
                          ('charge.refunded','charge.dispute.created','charge.dispute.updated','charge.dispute.closed','transfer.reversed')
                  )
                """;
    private final JdbcClient jdbc;
    private final StripeConnectSettings identity;
    private final StripeCheckoutSettings config;

    PaidMembershipEntitlements(JdbcClient jdbc, StripeConnectSettings identity, StripeCheckoutSettings config) {
        this.jdbc = jdbc;
        this.identity = identity;
        this.config = config;
    }

    /** Returns the original qualifying tier IDs by creator, with no inherited tiers. */
    @Transactional(readOnly = true)
    public Map<UUID, Set<UUID>> qualifyingTiers(UUID viewer, Collection<UUID> creatorIds, Instant at) {
        if (viewer == null || creatorIds.isEmpty() || !currentCoverageAvailable()) {
            return Map.of();
        }
        var tiers = new HashMap<UUID, Set<UUID>>();
        scope(jdbc.sql("SELECT DISTINCT c.creator_id, c.tier_id \n" +
                QUALIFYING_FROM.formatted("c.subscriber_user_id = :viewer AND c.creator_id IN (:creators)")), at)
                .param("viewer", viewer).param("creators", Set.copyOf(creatorIds))
                .query((row, ignored) -> new CreatorTier(row.getObject("creator_id", UUID.class), row.getObject("tier_id", UUID.class)))
                .list().forEach(pair -> tiers.computeIfAbsent(pair.creator(), ignored -> new HashSet<>()).add(pair.tier()));
        tiers.replaceAll((creator, qualifying) -> Set.copyOf(qualifying));
        return Map.copyOf(tiers);
    }

    /** Aggregated creator-owned cohort. No subscriber identities cross this boundary. */
    @Transactional(readOnly = true)
    public List<CreatorCoverage> creatorCoverage(UUID creator, Instant at) {
        if (!currentCoverageAvailable()) return List.of();
        return scope(jdbc.sql("""
                WITH qualifying AS (
                    SELECT DISTINCT s.id AS subscription_id, c.creator_id, c.tier_id, c.subscriber_user_id,
                        c.billing_interval, c.currency, c.amount_minor,
                        (s.cancel_at_period_end OR s.cancel_at IS NOT NULL) AS scheduled
                """ + QUALIFYING_FROM.formatted("c.creator_id = :creator") + """
                )
                SELECT q.tier_id, q.currency, count(*) AS active,
                    count(*) FILTER (WHERE q.billing_interval = 'MONTHLY') AS monthly,
                    count(*) FILTER (WHERE q.billing_interval = 'YEARLY') AS yearly,
                    count(*) FILTER (WHERE q.scheduled) AS scheduled,
                    count(*) FILTER (WHERE f.follower_user_id IS NOT NULL) AS paid_followers,
                    sum(q.amount_minor::numeric * CASE WHEN q.billing_interval = 'MONTHLY' THEN 12 ELSE 1 END) AS annual
                FROM qualifying q LEFT JOIN creator_follows f
                    ON f.creator_id = q.creator_id AND f.follower_user_id = q.subscriber_user_id
                GROUP BY q.tier_id, q.currency
                """), at).param("creator", creator)
                .query((row, ignored) -> new CreatorCoverage(row.getObject("tier_id", UUID.class), row.getString("currency"),
                        row.getLong("active"), row.getLong("monthly"), row.getLong("yearly"), row.getLong("scheduled"),
                        row.getLong("paid_followers"), row.getBigDecimal("annual").toBigIntegerExact())).list();
    }

    public boolean currentCoverageAvailable() {
        return config.enabled() && identity.enabled() && "sandbox".equals(identity.mode());
    }

    /** Current qualifying ordinary subscriptions by purchase currency, with no subscriber identifiers. */
    @Transactional(readOnly = true)
    public Optional<Map<String, Long>> platformCoverage(Instant at) {
        if (!currentCoverageAvailable()) return Optional.empty();
        Map<String, Long> totals = new HashMap<>();
        scope(jdbc.sql("SELECT c.currency, count(DISTINCT s.id) AS active\n"
                + QUALIFYING_FROM.formatted("true") + " GROUP BY c.currency"), at)
                .query((row, ignored) -> Map.entry(row.getString("currency"), row.getLong("active")))
                .list().forEach(entry -> totals.put(entry.getKey(), entry.getValue()));
        return Optional.of(Map.copyOf(totals));
    }

    public Instant freshnessCutoff(Instant at) {
        return at.minus(FRESHNESS);
    }

    private JdbcClient.StatementSpec scope(JdbcClient.StatementSpec query, Instant at) {
        return query.param("platform", identity.platformAccountId())
                .param("at", OffsetDateTime.ofInstant(at, ZoneOffset.UTC))
                .param("freshAfter", OffsetDateTime.ofInstant(freshnessCutoff(at), ZoneOffset.UTC));
    }

    public record CreatorCoverage(UUID tierId, String currency, long active, long monthly, long yearly,
                                  long scheduledCancellations, long paidFollowers, BigInteger annualMinor) { }

    private record CreatorTier(UUID creator, UUID tier) { }
}
