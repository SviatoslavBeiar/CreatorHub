package com.creatorhub.admin;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.creatorhub.admin.AdminApi.Restriction;
import com.creatorhub.admin.AdminApi.RestrictionState;
import com.creatorhub.admin.AdminApi.RestrictionType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class AccountRestrictionHistory {

    private static final String COLUMNS = """
            select id, restriction_type, reason, created_by, created_at, expires_at, revoked_by, revoked_at
            from account_restrictions where user_id = :user
            """;

    private final JdbcClient jdbc;

    AccountRestrictionHistory(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    List<Restriction> forUser(UUID userId, Instant now) {
        return jdbc.sql(COLUMNS + "order by created_at desc, id desc").param("user", userId)
                .query((row, count) -> restriction(row, now)).list();
    }

    Optional<Restriction> unclosed(UUID userId, Instant now) {
        return jdbc.sql(COLUMNS + "and revoked_at is null").param("user", userId)
                .query((row, count) -> restriction(row, now)).optional();
    }

    UUID create(UUID userId, RestrictionType type, String reason, UUID actor, Instant now, Instant expiresAt) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into account_restrictions (id, user_id, restriction_type, reason, created_by, created_at, expires_at)
                values (:id, :user, :type, :reason, :actor, :now, :expires)
                """).param("id", id).param("user", userId).param("type", type.name())
                .param("reason", reason).param("actor", actor).param("now", now.atOffset(ZoneOffset.UTC))
                .param("expires", expiresAt == null ? null : expiresAt.atOffset(ZoneOffset.UTC)).update();
        return id;
    }

    void close(UUID id, UUID actorId, Instant now) {
        int updated = jdbc.sql("""
                update account_restrictions set revoked_at = :now, revoked_by = :actor
                where id = :id and revoked_at is null
                """).param("id", id).param("actor", actorId).param("now", now.atOffset(ZoneOffset.UTC)).update();
        if (updated != 1) {
            throw new IllegalStateException("Restriction changed while its account was locked");
        }
    }

    private static Restriction restriction(ResultSet row, Instant now) throws SQLException {
        var type = RestrictionType.valueOf(row.getString("restriction_type"));
        Instant expires = time(row, "expires_at");
        Instant revoked = time(row, "revoked_at");
        boolean expired = expires != null && !expires.isAfter(now) && (revoked == null || !revoked.isBefore(expires));
        var state = expired ? RestrictionState.EXPIRED
                : revoked == null ? RestrictionState.ACTIVE : RestrictionState.REVOKED;
        return new Restriction(row.getObject("id", UUID.class), type, row.getString("reason"),
                row.getObject("created_by", UUID.class), time(row, "created_at"), expires,
                row.getObject("revoked_by", UUID.class), revoked, state);
    }

    private static Instant time(ResultSet row, String column) throws SQLException {
        OffsetDateTime value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
