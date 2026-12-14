package com.creatorhub.analytics;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.math.BigInteger;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.creatorhub.analytics.AnalyticsModels.Period;

@Repository
class AnalyticsFinance {
    private static final String MEMBERSHIPS = """
            SELECT s.id, s.environment, s.platform_account_id, s.latest_invoice_id, s.lifecycle_synced_at,
                s.provider_status, s.ended_at, s.cancel_at, s.cancel_at_period_end, s.billing_period_end,
                c.subscriber_user_id, c.tier_id, c.tier_name
            FROM checkout_sessions c JOIN stripe_subscriptions s ON s.checkout_id = c.id
                AND s.environment = c.environment AND s.platform_account_id = c.platform_account_id
            WHERE c.environment = 'sandbox' AND c.platform_account_id = :platform
              AND c.status = 'PAYMENT_CONFIRMED' AND s.initial_payment_status = 'CONFIRMED'
            """;
    private static final String OWNED_MEMBERSHIPS = MEMBERSHIPS + " AND c.creator_id = :creator ";

    // Both branches use the owning invoice to establish ordinary, currently reconciled historical payment evidence.
    // The limit before the selected range is needed only for initial payments, to find each subscriber's first collection.
    private static final String PAYMENT_EVIDENCE = """
            WITH memberships AS MATERIALIZED (%s), payment_facts AS (
                SELECT m.subscriber_user_id, m.tier_id, m.tier_name, i.id AS invoice_id,
                    i.provider_test_clock, p.id, p.stripe_charge_id, p.currency, p.amount_minor, p.application_fee_minor, p.paid_at, true AS initial
                FROM memberships m
                JOIN stripe_initial_payments p ON p.subscription_id = m.id
                    AND p.environment = m.environment AND p.platform_account_id = m.platform_account_id
                JOIN stripe_invoices i ON i.stripe_invoice_id = p.stripe_invoice_id
                    AND i.subscription_id = m.id AND i.environment = m.environment AND i.platform_account_id = m.platform_account_id
                WHERE i.billing_reason = 'subscription_create' AND i.status = 'paid' AND i.payment_state = 'PAID'
                    AND i.currency = p.currency AND i.amount_paid_minor = p.amount_minor AND i.amount_remaining_minor = 0
                    AND p.paid_at < :upper AND p.paid_at <= :at
                UNION ALL
                SELECT m.subscriber_user_id, m.tier_id, m.tier_name, i.id,
                    i.provider_test_clock, p.id, p.stripe_charge_id, p.currency, p.amount_minor, p.application_fee_minor, p.paid_at, false
                FROM memberships m
                JOIN stripe_invoices i ON i.subscription_id = m.id
                    AND i.environment = m.environment AND i.platform_account_id = m.platform_account_id
                JOIN stripe_recurring_payments p ON p.invoice_id = i.id
                    AND p.environment = i.environment AND p.platform_account_id = i.platform_account_id
                WHERE i.billing_reason = 'subscription_cycle' AND i.status = 'paid' AND i.payment_state = 'PAID'
                    AND i.currency = p.currency AND i.amount_paid_minor = p.amount_minor AND i.amount_remaining_minor = 0
                    AND p.paid_at >= :lower AND p.paid_at < :upper AND p.paid_at <= :at
            ), counted AS (
                SELECT *, count(*) OVER (PARTITION BY invoice_id) AS facts_per_invoice,
                    count(*) OVER (PARTITION BY stripe_charge_id) AS facts_per_charge FROM payment_facts
            )
            """;

    private static final String COLLECTIONS = PAYMENT_EVIDENCE.formatted(OWNED_MEMBERSHIPS) + """
            , ordinary AS (
                SELECT *, row_number() OVER (PARTITION BY subscriber_user_id, initial ORDER BY paid_at, id) AS sequence
                FROM counted WHERE provider_test_clock = false AND facts_per_invoice = 1 AND facts_per_charge = 1
            ), selected AS (
                SELECT *, ((CAST(timezone(:zone, paid_at) AS date) - CAST(:startDate AS date)) / :bucketDays) AS bucket
                FROM ordinary WHERE paid_at >= :lower
            )
            """;

    private static final String ENDINGS = """
            SELECT m.id, m.tier_name, m.ended_at FROM memberships m
            WHERE m.ended_at >= :lower AND m.ended_at < :upper AND m.ended_at <= :at
              AND EXISTS (SELECT 1 FROM stripe_invoices i WHERE i.subscription_id = m.id AND i.environment = m.environment
                    AND i.platform_account_id = m.platform_account_id AND i.billing_reason = 'subscription_create'
                    AND i.payment_state = 'PAID' AND i.provider_test_clock = false)
            """;

    private final JdbcClient jdbc;

    AnalyticsFinance(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    CollectionSnapshot collections(UUID creator, String platform, Period period, Instant at) {
        return bindings(COLLECTIONS + """
                , totals AS (
                    SELECT currency, tier_id, bucket, sum(amount_minor) AS gross, sum(application_fee_minor) AS fees,
                        count(*) AS payments, count(*) FILTER (WHERE NOT initial) AS renewals,
                        count(*) FILTER (WHERE initial AND sequence = 1) AS first_members,
                        count(*) FILTER (WHERE application_fee_minor IS NULL) AS missing_fees
                    FROM selected GROUP BY GROUPING SETS ((currency), (currency,tier_id), (currency,bucket))
                ), availability AS (
                    SELECT EXISTS (SELECT 1 FROM counted WHERE paid_at >= :lower
                        AND (provider_test_clock IS NULL OR provider_test_clock = false
                            AND (facts_per_invoice > 1 OR facts_per_charge > 1))) AS incomplete
                )
                SELECT totals.*, availability.incomplete FROM availability LEFT JOIN totals ON true
                """, creator, platform, period, at)
                .query(result -> {
                    // The availability row is present even when no collection was eligible.
                    result.next();
                    boolean incomplete = result.getBoolean("incomplete");
                    List<CollectionTotal> totals = new ArrayList<>();
                    do {
                        String currency = result.getString("currency");
                        if (currency != null) {
                            totals.add(new CollectionTotal(currency, result.getObject("tier_id", UUID.class),
                                    result.getObject("bucket", Integer.class), amount(result, "gross"),
                                    result.getLong("missing_fees") == 0 ? amount(result, "fees") : null,
                                    result.getLong("payments"), result.getLong("renewals"), result.getLong("first_members")));
                        }
                    } while (result.next());
                    return new CollectionSnapshot(List.copyOf(totals), incomplete);
                });
    }

    PlatformCollections.Report platformCollections(String platform, Instant from, Instant to, Instant at) {
        return jdbc.sql(PAYMENT_EVIDENCE.formatted(MEMBERSHIPS) + """
                , totals AS (
                    SELECT currency, sum(amount_minor) AS gross, sum(application_fee_minor) AS fees,
                        count(*) AS payments, count(*) FILTER (WHERE application_fee_minor IS NULL) AS missing_fees
                    FROM counted
                    WHERE provider_test_clock = false AND facts_per_invoice = 1 AND facts_per_charge = 1
                        AND paid_at >= :lower
                    GROUP BY currency
                ), availability AS (
                    SELECT EXISTS (SELECT 1 FROM counted WHERE paid_at >= :lower
                        AND (provider_test_clock IS NULL OR provider_test_clock = false
                            AND (facts_per_invoice > 1 OR facts_per_charge > 1))) AS incomplete
                )
                SELECT totals.*, availability.incomplete FROM availability LEFT JOIN totals ON true
                ORDER BY currency
                """).param("platform", platform).param("lower", utc(from)).param("upper", utc(to)).param("at", utc(at))
                .query(result -> {
                    result.next();
                    var status = result.getBoolean("incomplete")
                            ? PlatformCollections.Availability.PARTIAL : PlatformCollections.Availability.CURRENT;
                    List<PlatformCollections.Currency> totals = new ArrayList<>();
                    do {
                        String currency = result.getString("currency");
                        if (currency != null) {
                            totals.add(new PlatformCollections.Currency(currency, amount(result, "gross"),
                                    result.getLong("missing_fees") == 0 ? amount(result, "fees") : null,
                                    result.getLong("payments")));
                        }
                    } while (result.next());
                    return new PlatformCollections.Report(status, totals);
                });
    }

    Observations observations(UUID creator, String platform, Period period, Instant at, Instant freshAfter) {
        return bindings("WITH memberships AS MATERIALIZED (" + OWNED_MEMBERSHIPS + """
                ), ordinary AS (
                    SELECT m.* FROM memberships m
                    WHERE EXISTS (SELECT 1 FROM stripe_invoices i WHERE i.subscription_id = m.id
                        AND i.environment = m.environment AND i.platform_account_id = m.platform_account_id
                        AND i.billing_reason = 'subscription_create' AND i.payment_state = 'PAID' AND i.provider_test_clock = false)
                ), snapshots AS (
                    SELECT m.*, (m.provider_status IN ('active','past_due') AND (m.ended_at IS NULL OR m.ended_at > :at)
                        AND (m.cancel_at IS NULL OR m.cancel_at > :at)
                        AND (NOT m.cancel_at_period_end OR :at < COALESCE(m.cancel_at, m.billing_period_end))) AS eligible_lifecycle,
                        coverage.last_end, coverage.covering, coverage.fresh, latest.payment_state AS latest_payment
                    FROM ordinary m
                    CROSS JOIN LATERAL (
                        SELECT max(p.period_end) FILTER (WHERE p.period_start <= :at) AS last_end,
                            bool_or(p.period_start <= :at AND p.period_end > :at) AS covering,
                            bool_or(p.period_start <= :at AND p.period_end > :at
                                AND i.provider_test_clock = false AND i.financial_verified_at > :freshAfter
                                AND i.financial_verified_at <= :at) AS fresh
                        FROM stripe_paid_periods p JOIN stripe_invoices i ON i.id = p.invoice_id
                        WHERE p.subscription_id = m.id AND i.provider_test_clock IS DISTINCT FROM true
                    ) coverage
                    LEFT JOIN stripe_invoices latest ON latest.stripe_invoice_id = m.latest_invoice_id AND latest.subscription_id = m.id
                        AND latest.environment = m.environment AND latest.platform_account_id = m.platform_account_id
                        AND latest.provider_test_clock = false
                )
                SELECT count(*) FILTER (WHERE last_end <= :at) AS expired,
                    count(*) FILTER (WHERE provider_status NOT IN ('canceled','incomplete_expired')
                        AND (provider_status IN ('past_due','unpaid') OR latest_payment = 'FAILED')) AS problems,
                    count(*) FILTER (WHERE ended_at >= :lower AND ended_at < :upper AND ended_at <= :at) AS ended,
                    min(lifecycle_synced_at) FILTER (WHERE eligible_lifecycle AND covering) AS oldest,
                    coalesce(bool_or(eligible_lifecycle AND covering AND
                        (lifecycle_synced_at IS NULL OR lifecycle_synced_at <= :freshAfter OR lifecycle_synced_at > :at
                        OR NOT coalesce(fresh,false))), false) AS stale
                FROM snapshots
                """, creator, platform, period, at).param("freshAfter", utc(freshAfter))
                .query((row, ignored) -> new Observations(row.getLong("expired"), row.getLong("problems"), row.getLong("ended"),
                        instant(row, "oldest"), row.getBoolean("stale"))).single();
    }

    List<AnalyticsModels.Activity> activity(UUID creator, String platform, Period period, Instant at) {
        return bindings(COLLECTIONS + """
                , events AS (
                    SELECT id AS stable, paid_at AS occurred_at, tier_name AS label,
                        CASE WHEN initial AND sequence = 1 THEN 'NEW_PAID_MEMBER'
                             WHEN initial THEN 'PAYMENT' ELSE 'RENEWAL' END AS kind
                    FROM selected
                    UNION ALL SELECT id, ended_at, tier_name, 'MEMBERSHIP_ENDED' FROM (%s) ending
                    UNION ALL
                    SELECT f.follower_user_id, f.created_at, NULL, 'NEW_FOLLOWER' FROM creator_follows f
                    WHERE f.creator_id = :creator AND f.created_at >= :lower AND f.created_at < :upper AND f.created_at <= :at
                    UNION ALL
                    SELECT c.id, c.created_at, p.title, 'COMMENT'
                    FROM posts p JOIN comments c ON c.post_id = p.id LEFT JOIN comments parent ON parent.id = c.parent_id
                    WHERE p.creator_id = :creator AND c.status = 'VISIBLE' AND parent.hidden_at IS NULL
                        AND c.created_at >= :lower AND c.created_at < :upper AND c.created_at <= :at
                )
                SELECT kind, occurred_at, label FROM events ORDER BY occurred_at DESC, kind, stable LIMIT 20
                """.formatted(ENDINGS), creator, platform, period, at)
                .query((row, ignored) -> new AnalyticsModels.Activity(row.getString("kind"),
                        instant(row,"occurred_at"), row.getString("label"))).list();
    }

    private JdbcClient.StatementSpec bindings(String sql, UUID creator, String platform, Period range, Instant at) {
        var statement = jdbc.sql(sql).param("creator", creator).param("platform", platform)
                .param("lower", utc(range.start())).param("upper", utc(range.endExclusive())).param("at", utc(at));
        if (sql.contains(":zone")) {
            statement.param("zone", range.timezone()).param("startDate", range.startDate()).param("bucketDays", range.bucketDays());
        }
        return statement;
    }

    static OffsetDateTime utc(Instant at) { return at.atOffset(ZoneOffset.UTC); }

    private static BigInteger amount(ResultSet row, String column) throws SQLException {
        return row.getBigDecimal(column).toBigIntegerExact();
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        var value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    record CollectionTotal(String currency, UUID tierId, Integer bucket, BigInteger gross, BigInteger fees,
                           long payments, long renewals, long newPaidMembers) { }

    record CollectionSnapshot(List<CollectionTotal> totals, boolean incomplete) { }

    record Observations(long expiredAccess, long paymentProblems, long endedMemberships,
                        Instant oldestLifecycleObservationAt, boolean stale) { }
}
