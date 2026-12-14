package com.creatorhub.shared.outbox;

import java.sql.Types;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Durable notification facts recorded in the transaction that changed the source aggregate. */
@Component
public class DomainOutbox {
    public enum Kind {
        FOLLOW_CREATED, COMMENT_CREATED, COMMENT_REPLY_CREATED, POST_LIKED, COMMENT_LIKED, POST_PUBLISHED,
        MEMBERSHIP_STARTED, MEMBERSHIP_RENEWED, MEMBERSHIP_CANCELLATION_SCHEDULED, MEMBERSHIP_RESUMED, MEMBERSHIP_ENDED,
        PAYMENT_SUCCEEDED, PAYMENT_FAILED, PAYMENT_RECOVERED, CONNECT_ACCOUNT_READY, CONNECT_ACCOUNT_RESTRICTED,
        ACCOUNT_RESTRICTED, ACCOUNT_RESTORED, REPORT_RESOLVED, REPORT_DISMISSED,
        PLATFORM_CONTENT_HIDDEN, PLATFORM_CONTENT_RESTORED
    }

    private final JdbcClient jdbc;

    DomainOutbox(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void append(Kind kind, UUID resourceId, UUID actorId, UUID relatedId, UUID recipientId, String dedupKey,
                       Instant occurredAt) {
        if (dedupKey == null || !dedupKey.matches("[A-Za-z0-9._:-]{1,160}")) {
            throw new IllegalArgumentException("Invalid outbox identity.");
        }
        jdbc.sql("""
                insert into outbox_events
                    (id,kind,schema_version,resource_id,actor_id,related_id,recipient_id,dedup_key,occurred_at,next_attempt_at)
                values (:id,:kind,1,:resource,:actor,:related,:recipient,:dedup,:occurred,clock_timestamp())
                on conflict (kind,dedup_key) do nothing
                """).param("id", UUID.randomUUID()).param("kind", kind.name())
                .param("resource", Objects.requireNonNull(resourceId)).param("actor", actorId, Types.OTHER)
                .param("related", relatedId, Types.OTHER).param("recipient", recipientId, Types.OTHER)
                .param("dedup", dedupKey).param("occurred", occurredAt.atOffset(ZoneOffset.UTC)).update();
    }
}
