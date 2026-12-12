package com.creatorhub.billing.subscription;

import com.creatorhub.creator.CreatorVisibility;
import com.creatorhub.shared.outbox.DomainOutbox;
import com.creatorhub.shared.outbox.DomainOutbox.Kind;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import static com.creatorhub.billing.subscription.SubscriptionModels.*;

@Repository
class SubscriptionStore {
    private static final String PUBLISHED_CREATOR = CreatorVisibility.published("cr", "creator_account");
    private static final String SCOPED = """
            FROM stripe_subscriptions s JOIN checkout_sessions c ON c.id = s.checkout_id
              AND c.environment = s.environment AND c.platform_account_id = s.platform_account_id
            """;
    private static final String BINDING_FIELDS = """
            SELECT s.id, s.checkout_id, s.stripe_subscription_id, s.stripe_subscription_item_id,
                   s.initial_payment_status, c.stripe_customer_id, c.stripe_price_id, c.destination_account_id,
                   c.amount_minor, c.currency, c.billing_interval, c.fee_percent
            """;
    private static final String BINDING_SCOPE = SCOPED + " WHERE s.environment = 'sandbox' AND s.platform_account_id = :platform";
    private static final String OWNER_FIELDS = """
            SELECT s.id, c.id AS checkout_id, c.tier_price_id, c.status, c.creator_name, c.tier_name,
                   CASE WHEN %1$s THEN cr.slug ELSE c.creator_slug END AS creator_slug,
                   CASE WHEN %1$s THEN cr.avatar_media_id ELSE NULL END AS creator_avatar_id,
                   c.amount_minor, c.currency, c.billing_interval, c.created_at, c.expires_at, p.paid_at,
                   s.provider_status, s.initial_payment_status, s.started_at, s.billing_period_start, s.billing_period_end,
                   s.cancel_at_period_end, s.cancel_at, s.ended_at, s.lifecycle_synced_at, s.reconciliation_status,
                   s.provider_managed_schedule, i.status AS latest_invoice_status, i.payment_state AS latest_invoice_payment_state,
                   (SELECT max(pp.period_end) FROM stripe_paid_periods pp
                     WHERE pp.subscription_id = s.id AND pp.period_start <= :now AND pp.period_end > :now) AS paid_through,
                   (:enabled AND s.platform_account_id = :platform AND NOT EXISTS (
                       SELECT 1 FROM stripe_subscription_operations op WHERE op.subscription_id = s.id AND op.status = 'PENDING'
                   )) AS mutation_enabled
            """.formatted(PUBLISHED_CREATOR);
    private static final String OWNER_SCOPE = SCOPED + """
            JOIN creator_profiles cr ON cr.id = c.creator_id
            JOIN users creator_account ON creator_account.id = cr.user_id
            LEFT JOIN stripe_initial_payments p ON p.subscription_id = s.id AND p.environment = s.environment
                 AND p.platform_account_id = s.platform_account_id
            LEFT JOIN stripe_invoices i ON i.subscription_id = s.id AND i.environment = s.environment
                 AND i.platform_account_id = s.platform_account_id AND i.stripe_invoice_id = s.latest_invoice_id
            WHERE c.subscriber_user_id = :owner
            """;
    private static final String INVOICE_SCOPE = " FROM stripe_invoices WHERE subscription_id = :membership";
    private static final String OPERATION_FIELDS = "id, subscription_id, desired_cancel, created_at, claim_token";
    private final JdbcClient jdbc;
    private final DomainOutbox outbox;

    SubscriptionStore(JdbcClient jdbc, DomainOutbox outbox) {
        this.jdbc = jdbc;
        this.outbox = outbox;
    }

    Page<Entry> memberships(UUID owner, String creator, boolean blocking, String platform, boolean enabled,
                            Instant now, int page, int size) {
        String scope = OWNER_SCOPE + (creator == null ? "" : " AND cr.slug = :creator")
                + (blocking ? " AND s.platform_account_id = :platform AND c.purchase_released_at IS NULL"
                        + " AND c.status NOT IN ('FAILED', 'EXPIRED')" : "");
        var records = jdbc.sql(OWNER_FIELDS + scope + " ORDER BY c.created_at DESC, s.id DESC LIMIT :size OFFSET :offset")
                .param("owner", owner).param("platform", platform).param("enabled", enabled).param("now", utc(now))
                .param("size", size).param("offset", (long) page * size);
        var total = jdbc.sql("SELECT count(*) " + scope).param("owner", owner);
        if (blocking) {
            total.param("platform", platform);
        }
        if (creator != null) {
            records.param("creator", creator);
            total.param("creator", creator);
        }
        return new Page<>(records.query((row, number) -> entry(row, now)).list(), total.query(Long.class).single(), page, size);
    }

    Optional<Entry> membership(UUID owner, UUID id, String platform, boolean enabled, Instant now) {
        return jdbc.sql(OWNER_FIELDS + OWNER_SCOPE + " AND s.id = :id").param("owner", owner).param("id", id)
                .param("platform", platform).param("enabled", enabled).param("now", utc(now))
                .query((row, number) -> entry(row, now)).optional();
    }

    Page<Invoice> invoices(UUID membership, int page, int size) {
        var invoices = jdbc.sql("SELECT *" + INVOICE_SCOPE + " ORDER BY created_at DESC NULLS LAST, id DESC LIMIT :size OFFSET :offset")
                .param("membership", membership).param("size", size).param("offset", (long) page * size)
                .query(SubscriptionStore::invoice).list();
        long total = jdbc.sql("SELECT count(*)" + INVOICE_SCOPE).param("membership", membership).query(Long.class).single();
        return new Page<>(invoices, total, page, size);
    }

    Optional<Binding> find(UUID membership, String platform) {
        return jdbc.sql(BINDING_FIELDS + BINDING_SCOPE + " AND s.id = :id").param("platform", platform)
                .param("id", membership).query(SubscriptionStore::binding).optional();
    }

    Optional<Binding> findProvider(String provider, String platform) {
        return jdbc.sql(BINDING_FIELDS + BINDING_SCOPE + " AND s.stripe_subscription_id = :provider")
                .param("platform", platform).param("provider", provider).query(SubscriptionStore::binding).optional();
    }

    Optional<String> customer(UUID owner, String platform) {
        return jdbc.sql("""
                SELECT m.stripe_customer_id FROM stripe_customers m WHERE m.user_id = :owner AND m.platform_account_id = :platform
                     AND m.environment = 'sandbox' AND m.stripe_customer_id IS NOT NULL
                     AND EXISTS (SELECT 1 FROM checkout_sessions c JOIN stripe_subscriptions s ON s.checkout_id = c.id
                         WHERE c.subscriber_user_id = m.user_id AND s.stripe_subscription_id IS NOT NULL
                         AND c.stripe_customer_id = m.stripe_customer_id AND c.environment = m.environment
                         AND c.platform_account_id = m.platform_account_id)
                """).param("owner", owner).param("platform", platform).query(String.class).optional();
    }

    UUID startObservation(Binding binding, Instant now, boolean cooldown, UUID mutationClaim) {
        UUID observation = UUID.randomUUID();
        int rows = jdbc.sql("""
                UPDATE stripe_subscriptions SET lifecycle_attempt_id = :observation, lifecycle_attempted_at = :now
                WHERE id = :id
                AND NOT EXISTS (
                    SELECT 1 FROM stripe_subscription_operations op
                    WHERE op.subscription_id = :id AND op.status = 'PENDING' AND op.lease_until > :now
                      AND op.claim_token IS DISTINCT FROM CAST(:mutationClaim AS uuid)
                )
                """ + (cooldown ? " AND (lifecycle_attempted_at IS NULL OR lifecycle_attempted_at <= :earliest)" : ""))
                .param("id", binding.id()).param("observation", observation).param("now", utc(now))
                .param("earliest", utc(now.minusSeconds(15))).param("mutationClaim", mutationClaim).update();
        if (rows != 1) {
            throw SubscriptionProblem.busy();
        }
        return observation;
    }

    boolean apply(Binding binding, ProviderState state, UUID observation, Instant now, boolean release) {
        var previous = jdbc.sql("""
                SELECT s.provider_status, s.cancel_at_period_end OR s.cancel_at IS NOT NULL AS scheduled,
                    s.initial_payment_status, c.subscriber_user_id, EXISTS(
                        SELECT 1 FROM stripe_invoices i WHERE i.subscription_id = s.id AND i.provider_test_clock IS TRUE
                    ) AS simulated_history
                FROM stripe_subscriptions s JOIN checkout_sessions c ON c.id = s.checkout_id
                WHERE s.id = :id AND s.lifecycle_attempt_id = :attempt FOR UPDATE OF s
                """).param("id", binding.id()).param("attempt", observation).query((row, ignored) -> new PriorLifecycle(
                        row.getString("provider_status"), row.getBoolean("scheduled"), row.getString("initial_payment_status"),
                        row.getObject("subscriber_user_id", UUID.class), row.getBoolean("simulated_history"))).optional();
        if (previous.isEmpty()) {
            return false;
        }
        int rows = jdbc.sql("""
                UPDATE stripe_subscriptions SET provider_status = :status, stripe_subscription_item_id = :item,
                    started_at = :startedAt,
                    billing_period_start = :periodStart, billing_period_end = :periodEnd, cancel_at_period_end = :scheduled,
                    cancel_at = :cancelAt, canceled_at = :canceledAt, ended_at = :endedAt, latest_invoice_id = :latestInvoice,
                    reconciliation_status = 'SYNCED', lifecycle_synced_at = :now, provider_managed_schedule = :externalSchedule
                WHERE id = :id AND lifecycle_attempt_id = :attempt
                  AND (provider_status NOT IN ('canceled', 'incomplete_expired') OR provider_status = :status)
                  AND (stripe_subscription_item_id IS NULL OR stripe_subscription_item_id = :item)
                """).param("id", binding.id()).param("attempt", observation).param("status", state.status()).param("item", state.itemId())
                .param("startedAt", utc(state.startedAt())).param("periodStart", utc(state.periodStart())).param("periodEnd", utc(state.periodEnd()))
                .param("scheduled", state.cancelAtPeriodEnd()).param("cancelAt", utc(state.cancelAt())).param("canceledAt", utc(state.canceledAt()))
                .param("endedAt", utc(state.endedAt())).param("latestInvoice", state.latestInvoice()).param("now", utc(now))
                .param("externalSchedule", state.scheduledByOtherFlow()).update();
        if (rows == 1 && release) {
            jdbc.sql("""
                    UPDATE checkout_sessions SET purchase_released_at = :now
                    WHERE id = :checkout AND status = 'PAYMENT_CONFIRMED' AND purchase_released_at IS NULL
                    """).param("checkout", binding.checkout()).param("now", utc(now)).update();
        }
        if (rows == 1) {
            recordLifecycle(binding.id(), previous.get(), state, observation, now);
        }
        return rows == 1;
    }

    private void recordLifecycle(UUID membership, PriorLifecycle previous, ProviderState state, UUID observation, Instant now) {
        if (!Boolean.FALSE.equals(state.providerTestClock()) || previous.simulatedHistory()
                || !"CONFIRMED".equals(previous.initialPayment())
                || "canceled".equals(previous.status()) || "incomplete_expired".equals(previous.status())) {
            return;
        }
        Kind event;
        Instant at = now;
        boolean scheduled = state.cancelAtPeriodEnd() || state.cancelAt() != null;
        if (state.terminal()) {
            event = Kind.MEMBERSHIP_ENDED;
            if (state.endedAt() != null) at = state.endedAt();
        } else if (previous.scheduled() != scheduled) {
            event = scheduled ? Kind.MEMBERSHIP_CANCELLATION_SCHEDULED : Kind.MEMBERSHIP_RESUMED;
        } else {
            return;
        }
        outbox.append(event, membership, null, null, previous.subscriber(), observation.toString(), at);
    }

    void observationFailure(UUID membership, UUID observation, String status) {
        jdbc.sql("""
                UPDATE stripe_subscriptions SET reconciliation_status = :status
                WHERE id = :id AND lifecycle_attempt_id = :attempt
                """).param("id", membership).param("attempt", observation).param("status", status).update();
    }

    Operation reserve(UUID membership, boolean desired, Instant now) {
        jdbc.sql("SELECT id FROM stripe_subscriptions WHERE id = :id FOR UPDATE")
                .param("id", membership).query(UUID.class).optional().orElseThrow(SubscriptionProblem::missing);
        var pending = jdbc.sql("""
                SELECT id, desired_cancel FROM stripe_subscription_operations WHERE subscription_id = :membership AND status = 'PENDING'
                """).param("membership", membership).query((row, ignored) -> new Pending(row.getObject("id", UUID.class), row.getBoolean("desired_cancel")))
                .optional();
        if (pending.isPresent()) {
            if (pending.get().desired() != desired) {
                throw SubscriptionProblem.busy();
            }
            return claim(pending.get().id(), now).orElseThrow(SubscriptionProblem::busy);
        }
        UUID operation = UUID.randomUUID();
        UUID claimant = UUID.randomUUID();
        return jdbc.sql("""
                INSERT INTO stripe_subscription_operations (id, subscription_id, desired_cancel, status,
                    created_at, updated_at, lease_until, claim_token)
                VALUES (:id, :membership, :desired, 'PENDING', :now, :now, :lease, :claim)
                RETURNING
                """ + OPERATION_FIELDS)
                .param("id", operation).param("membership", membership).param("desired", desired)
                .param("now", utc(now)).param("lease", utc(now.plusSeconds(60))).param("claim", claimant)
                .query((row, ignored) -> operation(row, true)).single();
    }

    Optional<Operation> claim(UUID operation, Instant now) {
        return jdbc.sql("""
                UPDATE stripe_subscription_operations SET lease_until = :lease, claim_token = :claim, updated_at = :now
                WHERE id = :id AND status = 'PENDING' AND lease_until <= :now RETURNING
                """ + OPERATION_FIELDS).param("id", operation).param("now", utc(now)).param("lease", utc(now.plusSeconds(60)))
                .param("claim", UUID.randomUUID()).query((row, ignored) -> operation(row, false)).optional();
    }

    void finish(Operation operation, String status, Instant now) {
        jdbc.sql("""
                UPDATE stripe_subscription_operations SET status = :status, updated_at = :now, claim_token = null, lease_until = null
                WHERE id = :id AND status = 'PENDING' AND claim_token = :claim
                """).param("id", operation.id()).param("claim", operation.claimToken()).param("status", status)
                .param("now", utc(now)).update();
    }

    private static Binding binding(ResultSet row, int ignored) throws SQLException {
        return new Binding(row.getObject("id", UUID.class), row.getObject("checkout_id", UUID.class), row.getString("stripe_subscription_id"),
                row.getString("stripe_customer_id"), row.getString("stripe_price_id"), row.getString("destination_account_id"),
                row.getString("stripe_subscription_item_id"), row.getLong("amount_minor"), row.getString("currency"),
                row.getString("billing_interval"), row.getBigDecimal("fee_percent"), row.getString("initial_payment_status"));
    }

    private record PriorLifecycle(String status, boolean scheduled, String initialPayment, UUID subscriber,
                                  boolean simulatedHistory) { }

    private static Operation operation(ResultSet row, boolean first) throws SQLException {
        return new Operation(row.getObject("id", UUID.class), row.getObject("subscription_id", UUID.class),
                row.getBoolean("desired_cancel"), instant(row, "created_at"), row.getObject("claim_token", UUID.class), first);
    }

    private static Entry entry(ResultSet row, Instant now) throws SQLException {
        String sync = row.getString("reconciliation_status");
        String status = "MISMATCH".equals(sync) ? "unknown" : row.getString("provider_status");
        var periodEnd = instant(row, "billing_period_end");
        var scheduled = row.getBoolean("cancel_at_period_end");
        var externalSchedule = row.getBoolean("provider_managed_schedule");
        var canChange = row.getBoolean("mutation_enabled") && manageable(status) && !externalSchedule;
        var next = "SYNCED".equals(sync) && ("active".equals(status) || "trialing".equals(status))
                && !scheduled && !externalSchedule && periodEnd != null && periodEnd.isAfter(now) ? periodEnd : null;
        return new Entry(row.getObject("id", UUID.class), row.getObject("checkout_id", UUID.class),
                row.getObject("tier_price_id", UUID.class), row.getString("status"), row.getString("creator_slug"), row.getString("creator_name"),
                CreatorVisibility.mediaUrl(row.getObject("creator_avatar_id", UUID.class)),
                row.getString("tier_name"), row.getLong("amount_minor"), row.getString("currency"), row.getString("billing_interval"),
                instant(row, "created_at"), instant(row, "expires_at"), instant(row, "paid_at"), status, row.getString("initial_payment_status"),
                instant(row, "started_at"), instant(row, "billing_period_start"), periodEnd, scheduled, instant(row, "cancel_at"), instant(row, "ended_at"),
                row.getString("latest_invoice_status"), row.getString("latest_invoice_payment_state"), instant(row, "lifecycle_synced_at"),
                sync, next, instant(row, "paid_through"), canChange && !scheduled, canChange && scheduled);
    }

    private static Invoice invoice(ResultSet row, int ignored) throws SQLException {
        return new Invoice(row.getObject("id", UUID.class), row.getString("status"), row.getString("billing_reason"), row.getString("currency"),
                row.getLong("amount_due_minor"), row.getLong("amount_paid_minor"), row.getLong("amount_remaining_minor"), instant(row, "period_start"),
                instant(row, "period_end"), instant(row, "created_at"), instant(row, "paid_at"), instant(row, "next_payment_attempt"), row.getString("payment_state"));
    }

    private static OffsetDateTime utc(Instant time) {
        return time == null ? null : time.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet row, String name) throws SQLException {
        OffsetDateTime value = row.getObject(name, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private record Pending(UUID id, boolean desired) {}
}
