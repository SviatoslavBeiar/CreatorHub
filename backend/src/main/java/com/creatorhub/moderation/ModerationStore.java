package com.creatorhub.moderation;

import com.creatorhub.admin.AdminApi.Page;
import com.creatorhub.moderation.ModerationApi.ActionKind;
import com.creatorhub.moderation.ModerationApi.CaseAction;
import com.creatorhub.moderation.ModerationApi.CaseReport;
import com.creatorhub.moderation.ModerationApi.CaseStatus;
import com.creatorhub.moderation.ModerationApi.CaseSummary;
import com.creatorhub.moderation.ModerationApi.Category;
import com.creatorhub.moderation.ModerationApi.ReportReceipt;
import com.creatorhub.moderation.ModerationApi.Resolution;
import com.creatorhub.moderation.ModerationApi.SubmitReport;
import com.creatorhub.moderation.ModerationApi.TargetType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
class ModerationStore {
    private static final String CASE_COLUMNS = """
            c.id, c.target_type, c.target_id, c.owner_user_id, c.assignee_user_id, c.status,
            c.created_at, c.resolved_at, c.platform_restricted, c.resolution_reason
            """;
    private static final String CASE_REPORT_COUNT = """
            (select count(*) from content_reports r where r.case_id = c.id) as report_count
            """;
    private static final String SCOPE = """
            and c.owner_user_id <> :actor and (:admin or not exists (
                select 1 from user_roles ur join roles ar on ar.id = ur.role_id
                where ur.user_id = c.owner_user_id
                    and (ar.name in ('ADMIN', 'MODERATOR') or (c.target_type = 'USER' and ar.name <> 'USER'))
            ))
            """;
    private static final String RECEIPT_COLUMNS = "r.id, c.target_type, r.submitted_at, c.status";
    private final JdbcClient jdbc;

    ModerationStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    long recentReportCount(UUID reporter, Instant since) {
        return jdbc.sql("select count(*) from content_reports where reporter_user_id = :reporter and submitted_at > :since")
                .param("reporter", reporter).param("since", utc(since)).query(Long.class).single();
    }

    UUID openCase(TargetType type, UUID target, UUID owner, Instant now) {
        return jdbc.sql("""
                insert into moderation_cases (id, target_type, target_id, owner_user_id, status, created_at)
                values (:id, :type, :target, :owner, 'OPEN', :now)
                on conflict (target_type, target_id) where status in ('OPEN', 'IN_REVIEW')
                do update set target_id = excluded.target_id
                returning id
                """).param("id", UUID.randomUUID()).param("type", type.name()).param("target", target)
                .param("owner", owner).param("now", utc(now)).query(UUID.class).single();
    }

    Optional<ReportReceipt> insertReport(UUID caseId, UUID reporter, SubmitReport report, Instant now) {
        return jdbc.sql("""
                with inserted as (
                    insert into content_reports (id, case_id, reporter_user_id, category, explanation, submitted_at)
                    values (:id, :case, :reporter, :category, :explanation, :now)
                    on conflict (case_id, reporter_user_id) do nothing
                    returning id, case_id, submitted_at
                )
                select %s from inserted r join moderation_cases c on c.id = r.case_id
                """.formatted(RECEIPT_COLUMNS)).param("id", UUID.randomUUID()).param("case", caseId)
                .param("reporter", reporter).param("category", report.category().name())
                .param("explanation", report.explanation(), Types.VARCHAR).param("now", utc(now))
                .query((row, index) -> receipt(row)).optional();
    }

    Page<ReportReceipt> history(UUID reporter, int page, int size) {
        long total = jdbc.sql("select count(*) from content_reports where reporter_user_id = :reporter")
                .param("reporter", reporter).query(Long.class).single();
        var records = jdbc.sql("""
                select %s from content_reports r join moderation_cases c on c.id = r.case_id
                where r.reporter_user_id = :reporter
                order by r.submitted_at desc, r.id desc limit :size offset :offset
                """.formatted(RECEIPT_COLUMNS)).param("reporter", reporter).param("size", size)
                .param("offset", (long) page * size).query((row, index) -> receipt(row)).list();
        return new Page<>(records, page, size, total);
    }

    Page<CaseSummary> queue(CaseStatus status, TargetType type, Category category, Instant from, Instant to,
                            UUID query, UUID actor, boolean admin, int page, int size) {
        var where = new StringBuilder("where true\n").append(SCOPE);
        Map<String, Object> parameters = new HashMap<>();
        parameters.put("admin", admin);
        parameters.put("actor", actor);
        if (status != null) {
            where.append("and c.status = :status\n");
            parameters.put("status", status.name());
        }
        if (type != null) {
            where.append("and c.target_type = :type\n");
            parameters.put("type", type.name());
        }
        if (category != null) {
            where.append("""
                    and exists (select 1 from content_reports r where r.case_id = c.id and r.category = :category)
                    """);
            parameters.put("category", category.name());
        }
        if (from != null) {
            where.append("and c.created_at >= :from\n");
            parameters.put("from", utc(from));
        }
        if (to != null) {
            where.append("and c.created_at < :to\n");
            parameters.put("to", utc(to));
        }
        if (query != null) {
            where.append("and (c.id = :query or c.target_id = :query or c.owner_user_id = :query)\n");
            parameters.put("query", query);
        }
        long total = jdbc.sql("select count(*) from moderation_cases c " + where)
                .params(parameters).query(Long.class).single();
        var summaries = jdbc.sql("""
                with matches as (
                    select %s from moderation_cases c
                    %s order by c.created_at desc, c.id desc limit :size offset :offset
                )
                select c.*, %s from matches c order by c.created_at desc, c.id desc
                """.formatted(CASE_COLUMNS, where, CASE_REPORT_COUNT))
                .params(parameters).param("size", size).param("offset", (long) page * size)
                .query((row, index) -> summary(row)).list();
        return new Page<>(summaries, page, size, total);
    }

    Optional<StoredCase> find(UUID id, UUID actor, boolean admin, boolean lock) {
        return jdbc.sql("select " + CASE_COLUMNS + ", " + CASE_REPORT_COUNT + " from moderation_cases c where c.id = :id "
                        + SCOPE + (lock ? "for update of c" : ""))
                .param("id", id).param("actor", actor).param("admin", admin)
                .query((row, index) -> new StoredCase(summary(row), row.getString("resolution_reason"))).optional();
    }

    Page<CaseReport> reports(CaseSummary summary, int page, int size) {
        var rows = jdbc.sql("""
                select id, reporter_user_id, category, explanation, submitted_at from content_reports
                where case_id = :case order by submitted_at desc, id desc limit :size offset :offset
                """).param("case", summary.id()).param("size", size).param("offset", (long) page * size)
                .query((row, index) -> new CaseReport(id(row, "id"), id(row, "reporter_user_id"),
                        Category.valueOf(row.getString("category")), row.getString("explanation"),
                        instant(row, "submitted_at"))).list();
        return new Page<>(rows, page, size, summary.reportCount());
    }

    List<CaseAction> actions(UUID caseId, int limit) {
        return jdbc.sql("""
                select kind, actor_user_id, reason, created_at, previous_assignee_user_id, assignee_user_id
                from moderation_actions where case_id = :case order by created_at desc, id desc limit :limit
                """).param("case", caseId).param("limit", limit)
                .query((row, index) -> new CaseAction(ActionKind.valueOf(row.getString("kind")),
                        id(row, "actor_user_id"), row.getString("reason"), instant(row, "created_at"),
                        id(row, "previous_assignee_user_id"), id(row, "assignee_user_id"))).list();
    }

    void assign(UUID caseId, UUID assignee) {
        jdbc.sql("update moderation_cases set status = 'IN_REVIEW', assignee_user_id = :assignee where id = :id")
                .param("assignee", assignee).param("id", caseId).update();
    }

    void resolve(UUID caseId, CaseStatus status, String reason, boolean hidden, Instant now) {
        jdbc.sql("""
                update moderation_cases set status = :status, resolved_at = :now,
                    resolution_reason = :reason, platform_restricted = :hidden where id = :id
                """).param("status", status.name()).param("now", utc(now)).param("reason", reason)
                .param("hidden", hidden).param("id", caseId).update();
    }

    void restore(UUID caseId) {
        jdbc.sql("update moderation_cases set platform_restricted = false where id = :id")
                .param("id", caseId).update();
    }

    void action(UUID caseId, UUID actor, ActionKind kind, String reason, UUID previousAssignee, UUID assignee, Instant at) {
        jdbc.sql("""
                insert into moderation_actions
                    (id, case_id, actor_user_id, kind, reason, previous_assignee_user_id, assignee_user_id, created_at)
                values (:id, :case, :actor, :kind, :reason, :previousAssignee, :assignee, :at)
                """).param("id", UUID.randomUUID()).param("case", caseId).param("actor", actor)
                .param("kind", kind.name()).param("reason", reason, Types.VARCHAR)
                .param("previousAssignee", previousAssignee, Types.OTHER).param("assignee", assignee, Types.OTHER)
                .param("at", utc(at)).update();
    }

    private static ReportReceipt receipt(ResultSet row) throws SQLException {
        CaseStatus status = CaseStatus.valueOf(row.getString("status"));
        Resolution resolution = switch (status) {
            case DISMISSED -> Resolution.NO_ACTION;
            case RESOLVED -> Resolution.REVIEW_COMPLETED;
            default -> null;
        };
        return new ReportReceipt(id(row, "id"), TargetType.valueOf(row.getString("target_type")),
                instant(row, "submitted_at"), status, resolution);
    }

    private static CaseSummary summary(ResultSet row) throws SQLException {
        return new CaseSummary(id(row, "id"), TargetType.valueOf(row.getString("target_type")),
                id(row, "target_id"), id(row, "owner_user_id"), id(row, "assignee_user_id"),
                CaseStatus.valueOf(row.getString("status")), instant(row, "created_at"), instant(row, "resolved_at"),
                row.getLong("report_count"), row.getBoolean("platform_restricted"));
    }

    private static OffsetDateTime utc(Instant at) {
        return at.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet row, String name) throws SQLException {
        OffsetDateTime date = row.getObject(name, OffsetDateTime.class);
        return date == null ? null : date.toInstant();
    }

    private static UUID id(ResultSet row, String name) throws SQLException {
        return row.getObject(name, UUID.class);
    }

    record StoredCase(CaseSummary summary, String resolutionReason) {}
}
