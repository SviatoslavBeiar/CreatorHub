package com.creatorhub.billing.connect;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import com.creatorhub.billing.connect.ConnectModels.ConnectedAccount;
import com.creatorhub.billing.connect.ConnectModels.Requirements;
import com.creatorhub.billing.connect.ConnectModels.Status;
import com.creatorhub.creator.CreatorVisibility;
import com.creatorhub.shared.outbox.DomainOutbox;
import com.creatorhub.shared.outbox.DomainOutbox.Kind;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class ConnectStorage {
    private static final String SCOPED = """
            select * from creator_stripe_accounts where environment = 'sandbox' and platform_account_id = :platform
            """;

    private final JdbcClient jdbc;
    private final StripeConnectSettings settings;
    private final DomainOutbox outbox;

    ConnectStorage(JdbcClient jdbc, StripeConnectSettings settings, DomainOutbox outbox) {
        this.jdbc = jdbc;
        this.settings = settings;
        this.outbox = outbox;
    }

    Optional<ConnectedAccount> findOwner(UUID creator) {
        return jdbc.sql(SCOPED + " and creator_id = :creator for update")
                .param("platform", settings.platformAccountId()).param("creator", creator)
                .query(ConnectStorage::fromRow).optional();
    }

    Optional<ConnectedAccount> findCheckoutDestination(UUID creator) {
        return jdbc.sql(SCOPED + " and creator_id = :creator")
                .param("platform", settings.platformAccountId()).param("creator", creator)
                .query(ConnectStorage::fromRow).optional();
    }

    Optional<ConnectedAccount> lockDueForCheckout(Instant now, Instant staleBefore, Instant retryBefore) {
        return jdbc.sql("""
                select a.* from creator_stripe_accounts a
                join creator_profiles c on c.id = a.creator_id
                join users u on u.id = c.user_id
                where a.environment = 'sandbox' and a.platform_account_id = :platform and a.country = :country
                  and a.stripe_account_id is not null and a.status <> 'DISCONNECTED'
                  and (a.last_synced_at is null or a.last_synced_at <= :staleBefore)
                  and (a.last_sync_attempt_at is null or a.last_sync_attempt_at <= :retryBefore)
                  and
                """ + CreatorVisibility.published("c", "u") + """

                order by a.last_sync_attempt_at nulls first, a.id
                limit 1 for update of a skip locked
                """).param("platform", settings.platformAccountId()).param("country", settings.platformCountry())
                .param("now", utc(now)).param("staleBefore", utc(staleBefore)).param("retryBefore", utc(retryBefore))
                .query(ConnectStorage::fromRow).optional();
    }

    Optional<ConnectedAccount> findProvider(String providerId) {
        return jdbc.sql(SCOPED + " and stripe_account_id = :provider for update")
                .param("platform", settings.platformAccountId()).param("provider", providerId)
                .query(ConnectStorage::fromRow).optional();
    }

    ConnectedAccount reserve(UUID creator, String country, Instant now) {
        return jdbc.sql("""
                insert into creator_stripe_accounts (id, creator_id, environment, platform_account_id, country,
                    status, created_at, updated_at, last_sync_attempt_at)
                values (:id, :creator, 'sandbox', :platform, :country, 'CREATING', :now, :now, :now)
                returning *
                """).param("id", UUID.randomUUID()).param("creator", creator).param("platform", settings.platformAccountId())
                .param("country", country).param("now", utc(now)).query(ConnectStorage::fromRow).single();
    }

    ConnectedAccount beginAttempt(ConnectedAccount account, Instant now) {
        return jdbc.sql("""
                update creator_stripe_accounts set version = version + 1,
                    last_sync_attempt_at = greatest(last_sync_attempt_at, :now), updated_at = greatest(updated_at, :now)
                where id = :id returning *
                """).param("id", account.id()).param("now", utc(now)).query(ConnectStorage::fromRow).single();
    }

    void attach(ConnectedAccount reservation, StripeConnectGateway.Account provider, Instant now) {
        if (providerUpdate(reservation, provider, now, "stripe_account_id is null").update() == 1) {
            recordReadiness(reservation, Status.from(provider), now);
        }
    }

    boolean synchronize(ConnectedAccount attempt, StripeConnectGateway.Account provider, Instant now) {
        boolean applied = providerUpdate(attempt, provider, now, "version = :version and status <> 'DISCONNECTED'")
                .param("version", attempt.version()).update() == 1;
        if (applied) {
            recordReadiness(attempt, Status.from(provider), now);
        }
        return applied;
    }

    private JdbcClient.StatementSpec providerUpdate(ConnectedAccount account, StripeConnectGateway.Account provider,
                                                     Instant now, String guard) {
        return jdbc.sql("""
                update creator_stripe_accounts set stripe_account_id = :provider, status = :status,
                    card_payments_active = :card, transfers_active = :transfers, charges_enabled = :charges,
                    payouts_enabled = :payouts, details_submitted = :submitted, provider_restricted = :restricted,
                    currently_due = :due, past_due = :past, pending_verification = :pending,
                    last_synced_at = greatest(last_synced_at, :now), updated_at = greatest(updated_at, :now),
                    version = version + 1
                where id = :id and
                """ + guard).param("id", account.id()).param("provider", provider.id())
                .param("status", Status.from(provider).name()).param("card", provider.cardPaymentsActive())
                .param("transfers", provider.transfersActive()).param("charges", provider.chargesEnabled())
                .param("payouts", provider.payoutsEnabled()).param("submitted", provider.detailsSubmitted())
                .param("restricted", provider.restricted()).param("due", provider.currentlyDue())
                .param("past", provider.pastDue()).param("pending", provider.pendingVerification()).param("now", utc(now));
    }

    void markFailure(ConnectedAccount attempt, Instant now) {
        mark("version = :version", attempt.id(), Status.SYNC_ERROR, now).param("version", attempt.version()).update();
    }

    boolean markMissing(ConnectedAccount attempt, Instant now) {
        boolean applied = mark("version = :version", attempt.id(), Status.DISCONNECTED, now)
                .param("version", attempt.version()).update() == 1;
        if (applied) {
            recordReadiness(attempt, Status.DISCONNECTED, now);
        }
        return applied;
    }

    void deauthorize(ConnectedAccount account, Instant now) {
        if (mark("true", account.id(), Status.DISCONNECTED, now).update() == 1) {
            recordReadiness(account, Status.DISCONNECTED, now);
        }
    }

    private void recordReadiness(ConnectedAccount previous, Status next, Instant now) {
        var old = previous.status();
        boolean previouslyReady = old == Status.READY || old == Status.SYNC_ERROR
                && previous.lastSyncedAt() != null && previous.detailsSubmitted() && !previous.providerRestricted()
                && previous.requirements().currentlyDue() == 0 && previous.requirements().pastDue() == 0
                && previous.requirements().pendingVerification() == 0 && previous.cardPaymentsActive()
                && previous.transfersActive() && previous.chargesEnabled() && previous.payoutsEnabled();
        Kind kind;
        if (next == Status.READY && !previouslyReady) {
            kind = Kind.CONNECT_ACCOUNT_READY;
        } else if (next == Status.DISCONNECTED || next == Status.RESTRICTED && (previouslyReady
                || (old != Status.SYNC_ERROR && old != Status.RESTRICTED))) {
            kind = Kind.CONNECT_ACCOUNT_RESTRICTED;
        } else {
            return;
        }
        UUID recipient = jdbc.sql("""
                select c.user_id from creator_stripe_accounts s join creator_profiles c on c.id = s.creator_id
                where s.id = :mapping
                """).param("mapping", previous.id()).query(UUID.class).single();
        outbox.append(kind, previous.id(), null, null, recipient, previous.id() + ":" + (previous.version() + 1), now);
    }

    private JdbcClient.StatementSpec mark(String guard, UUID id, Status status, Instant now) {
        return jdbc.sql("""
                update creator_stripe_accounts set status = :status,
                    updated_at = greatest(updated_at, :now), version = version + 1
                where id = :id and status <> 'DISCONNECTED' and
                """ + guard).param("status", status.name()).param("now", utc(now)).param("id", id);
    }

    private static ConnectedAccount fromRow(ResultSet row, int index) throws SQLException {
        return new ConnectedAccount(row.getObject("id", UUID.class), row.getString("stripe_account_id"),
                row.getString("country"), Status.valueOf(row.getString("status")), row.getBoolean("details_submitted"),
                row.getBoolean("card_payments_active"), row.getBoolean("transfers_active"),
                row.getBoolean("charges_enabled"), row.getBoolean("payouts_enabled"),
                row.getBoolean("provider_restricted"),
                new Requirements(row.getInt("currently_due"), row.getInt("past_due"), row.getInt("pending_verification")),
                instant(row, "created_at"), instant(row, "last_sync_attempt_at"), instant(row, "last_synced_at"),
                row.getLong("version"));
    }

    private static OffsetDateTime utc(Instant time) {
        return OffsetDateTime.ofInstant(time, ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet row, String name) throws SQLException {
        OffsetDateTime value = row.getObject(name, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
