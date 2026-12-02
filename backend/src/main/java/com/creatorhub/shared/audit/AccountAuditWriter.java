package com.creatorhub.shared.audit;

import java.sql.Types;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Component
public class AccountAuditWriter {

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    AccountAuditWriter(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void append(UUID actor, String action, UUID user, Instant at, Map<String, Object> metadata) {
        jdbc.sql("""
                insert into audit_logs (id, actor_user_id, action, target_type, target_id, metadata, created_at)
                values (:id, :actor, :action, 'USER', :target, cast(:metadata as jsonb), :now)
                """).param("id", UUID.randomUUID()).param("actor", actor, Types.OTHER).param("action", action)
                .param("target", user).param("metadata", json.writeValueAsString(metadata))
                .param("now", at.atOffset(ZoneOffset.UTC)).update();
    }
}
