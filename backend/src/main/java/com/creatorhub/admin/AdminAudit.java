package com.creatorhub.admin;

import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import com.creatorhub.admin.AdminApi.AuditAction;
import com.creatorhub.admin.AdminApi.AuditEvent;
import com.creatorhub.admin.AdminApi.Page;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Repository
class AdminAudit {

    private static final TypeReference<Map<String, Object>> METADATA = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    AdminAudit(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    void append(UUID actor, AuditAction action, UUID user, Instant at, Map<String, Object> metadata) {
        jdbc.sql("""
                insert into audit_logs (id, actor_user_id, action, target_type, target_id, metadata, created_at)
                values (:id, :actor, :action, 'USER', :target, cast(:metadata as jsonb), :now)
                """).param("id", UUID.randomUUID()).param("actor", actor, Types.OTHER).param("action", action.name())
                .param("target", user).param("metadata", json.writeValueAsString(metadata))
                .param("now", at.atOffset(ZoneOffset.UTC)).update();
    }

    boolean wasBootstrapped() {
        return jdbc.sql("select exists (select 1 from audit_logs where action = 'ADMIN_BOOTSTRAPPED')")
                .query(Boolean.class).single();
    }

    Page<AuditEvent> events(AuditAction action, UUID actorId, UUID targetId, Instant from, Instant to, int page, int size) {
        var where = new StringBuilder("where true\n");
        Map<String, Object> parameters = new HashMap<>();
        if (action != null) {
            where.append("and action = :action\n");
            parameters.put("action", action.name());
        }
        if (actorId != null) {
            where.append("and actor_user_id = :actor\n");
            parameters.put("actor", actorId);
        }
        if (targetId != null) {
            where.append("and target_id = :target\n");
            parameters.put("target", targetId);
        }
        if (from != null) {
            where.append("and created_at >= :from\n");
            parameters.put("from", from.atOffset(ZoneOffset.UTC));
        }
        if (to != null) {
            where.append("and created_at < :to\n");
            parameters.put("to", to.atOffset(ZoneOffset.UTC));
        }
        long total = jdbc.sql("select count(*) from audit_logs " + where)
                .params(parameters).query(Long.class).single();
        var events = jdbc.sql("""
                select id, actor_user_id, action, target_id, created_at, metadata
                from audit_logs
                """ + where + "order by created_at desc, id desc limit :size offset :offset")
                .params(parameters).param("size", size).param("offset", (long) page * size)
                .query((row, count) -> new AuditEvent(row.getObject("id", UUID.class),
                        row.getObject("actor_user_id", UUID.class), AuditAction.valueOf(row.getString("action")),
                        row.getObject("target_id", UUID.class), row.getObject("created_at", OffsetDateTime.class).toInstant(),
                        json.readValue(row.getString("metadata"), METADATA))).list();
        return new Page<>(events, page, size, total);
    }
}
