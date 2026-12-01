package com.creatorhub.auth;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class ActionTokens {

    enum Purpose {
        VERIFICATION("email_verification_tokens"), PASSWORD_RESET("password_reset_tokens");

        private final String table;

        Purpose(String table) {
            this.table = table;
        }
    }

    private final JdbcClient jdbc;

    ActionTokens(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    String issue(Purpose purpose, UUID userId, Instant now, Duration lifetime) {
        invalidate(purpose, userId, now);
        String token = AuthTokens.generate();
        jdbc.sql("insert into " + purpose.table + " (user_id, token_hash, created_at, expires_at) values (?, ?, ?, ?)")
                .params(userId, AuthTokens.digest(token), utc(now), utc(now.plus(lifetime)))
                .update();
        return token;
    }

    Optional<ActionToken> find(Purpose purpose, String digest) {
        return jdbc.sql("select id, user_id, expires_at, used_at from " + purpose.table + " where token_hash = ?")
                .param(digest)
                .query((row, count) -> new ActionToken(row.getObject("id", UUID.class), row.getObject("user_id", UUID.class),
                        row.getObject("expires_at", OffsetDateTime.class).toInstant(),
                        row.getObject("used_at", OffsetDateTime.class) != null))
                .optional();
    }

    boolean consume(Purpose purpose, UUID id, Instant now) {
        return jdbc.sql("update " + purpose.table + " set used_at = :now where id = :id and used_at is null and expires_at > :now")
                .param("id", id)
                .param("now", utc(now))
                .update() == 1;
    }

    void invalidate(Purpose purpose, UUID userId, Instant now) {
        jdbc.sql("update " + purpose.table + " set used_at = :now where user_id = :userId and used_at is null and expires_at > :now")
                .param("userId", userId)
                .param("now", utc(now))
                .update();
    }

    void deleteExpired(Instant now) {
        for (Purpose purpose : Purpose.values()) {
            jdbc.sql("delete from " + purpose.table + " where expires_at <= ?").param(utc(now)).update();
        }
    }

    private static OffsetDateTime utc(Instant time) {
        return time.atOffset(ZoneOffset.UTC);
    }

    record ActionToken(UUID id, UUID userId, Instant expiresAt, boolean used) {}
}
