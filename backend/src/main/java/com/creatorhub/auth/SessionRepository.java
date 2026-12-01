package com.creatorhub.auth;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class SessionRepository {

    private static final String ACTIVE = "revoked_at is null and expires_at > :now";
    private final JdbcClient jdbc;

    SessionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void create(UUID id, UUID userId, Instant now, Instant expiresAt, String device) {
        jdbc.sql("""
                insert into auth_sessions (id, user_id, family_id, created_at, expires_at, last_activity_at, device)
                values (:id, :user, :id, :now, :expires, :now, :device)
                """)
                .param("id", id).param("user", userId).param("now", utc(now))
                .param("expires", utc(expiresAt)).param("device", device, Types.VARCHAR).update();
    }

    void issue(UUID id, UUID userId, UUID family, String token, Instant now, Instant expiresAt) {
        jdbc.sql("""
                insert into refresh_tokens (id, user_id, family_id, token_hash, created_at, expires_at)
                values (?, ?, ?, ?, ?, ?)
                """).params(id, userId, family, AuthTokens.digest(token), utc(now), utc(expiresAt)).update();
    }

    Optional<RefreshRecord> findToken(String digest) {
        return jdbc.sql("""
                select t.id, t.user_id, t.family_id, t.consumed_at, t.revoked_at, t.expires_at as token_expires_at,
                       s.id as session_id, s.expires_at as session_expires_at, s.revoked_at as session_revoked_at
                from refresh_tokens t
                join auth_sessions s on s.user_id = t.user_id and s.family_id = t.family_id
                where t.token_hash = ?
                """).param(digest).query((row, count) -> new RefreshRecord(row.getObject("id", UUID.class),
                        row.getObject("user_id", UUID.class), row.getObject("family_id", UUID.class),
                        row.getObject("session_id", UUID.class), time(row, "consumed_at"), time(row, "revoked_at"),
                        time(row, "token_expires_at"), time(row, "session_expires_at"), time(row, "session_revoked_at")))
                .optional();
    }

    void replace(RefreshRecord old, UUID newId, String token, Instant now) {
        int consumed = jdbc.sql("""
                update refresh_tokens set consumed_at = :now, replaced_by = :replacement
                where id = :id and consumed_at is null and revoked_at is null
                """).param("now", utc(now)).param("replacement", newId).param("id", old.id()).update();
        if (consumed != 1) {
            throw new IllegalStateException("Refresh token changed while its account was locked");
        }
        issue(newId, old.userId(), old.familyId(), token, now, old.sessionExpiresAt());
        jdbc.sql("update auth_sessions set last_activity_at = ? where id = ?")
                .params(utc(now), old.sessionId()).update();
    }

    boolean active(UUID userId, UUID sessionId, Instant now) {
        return jdbc.sql("select exists (select 1 from auth_sessions where user_id = :user and id = :session and " + ACTIVE + ")")
                .param("user", userId).param("session", sessionId).param("now", utc(now))
                .query(Boolean.class).single();
    }

    List<AuthResponses.Session> list(UUID userId, UUID current, Instant now) {
        return jdbc.sql("""
                select id, created_at, expires_at, last_activity_at, device from auth_sessions
                where user_id = :user and
                """ + ACTIVE + " order by last_activity_at desc, id")
                .param("user", userId).param("now", utc(now)).query((row, count) -> {
                    UUID id = row.getObject("id", UUID.class);
                    return new AuthResponses.Session(id, id.equals(current), time(row, "created_at"),
                            time(row, "expires_at"), time(row, "last_activity_at"), row.getString("device"));
                }).list();
    }

    boolean revoke(UUID userId, UUID sessionId, Instant now) {
        int updated = jdbc.sql("update auth_sessions set revoked_at = :now where user_id = :user and id = :session and " + ACTIVE)
                .param("user", userId).param("session", sessionId).param("now", utc(now)).update();
        return updated == 1;
    }

    int revokeAll(UUID userId, Instant now) {
        return jdbc.sql("update auth_sessions set revoked_at = :now where user_id = :user and " + ACTIVE)
                .param("user", userId).param("now", utc(now)).update();
    }

    void deleteExpired(Instant now) {
        jdbc.sql("delete from auth_sessions where expires_at <= ?").param(utc(now)).update();
    }

    private static Instant time(ResultSet row, String column) throws SQLException {
        OffsetDateTime value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant time) {
        return time.atOffset(ZoneOffset.UTC);
    }

    record RefreshRecord(UUID id, UUID userId, UUID familyId, UUID sessionId, Instant consumedAt, Instant revokedAt,
                         Instant tokenExpiresAt, Instant sessionExpiresAt, Instant sessionRevokedAt) {

        boolean available(Instant now) {
            return revokedAt == null && sessionRevokedAt == null && now.isBefore(tokenExpiresAt)
                    && now.isBefore(sessionExpiresAt);
        }
    }
}
