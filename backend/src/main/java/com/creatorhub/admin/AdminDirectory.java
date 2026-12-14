package com.creatorhub.admin;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import com.creatorhub.admin.AdminApi.Overview;
import com.creatorhub.admin.AdminApi.Page;
import com.creatorhub.admin.AdminApi.UserSummary;
import com.creatorhub.creator.CreatorVisibility;
import com.creatorhub.user.GlobalRole;
import com.creatorhub.user.UserStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class AdminDirectory {

    private static final String EFFECTIVE_STATUS = """
            case when u.status = 'SUSPENDED' and u.suspended_until <= :now then 'ACTIVE' else u.status end
            """;
    private static final String ACCOUNT_SOURCE = """
            from users u
            left join user_profiles p on p.user_id = u.id
            """;
    private static final String ORDINARY_ACCOUNTS = """
            and exists (select 1 from user_roles ur join roles r on r.id = ur.role_id
                        where ur.user_id = u.id and r.name = 'USER')
            and not exists (select 1 from user_roles ur join roles r on r.id = ur.role_id
                            where ur.user_id = u.id and r.name <> 'USER')
            """;
    private static final String ACCOUNT_COLUMNS = """
            select u.id, u.username, coalesce(p.display_name, u.username) as display_name, u.created_at,
                   %s as status,
                   (u.status = 'ACTIVE'
                    or exists (select 1 from account_restrictions ar where ar.user_id = u.id)
                    or (u.status = 'DEACTIVATED' and exists (
                        select 1 from audit_logs l where l.target_id = u.id and l.action = 'USER_DEACTIVATED'
                    ))) as verified,
                   array(select r.name from user_roles ur join roles r on r.id = ur.role_id
                         where ur.user_id = u.id) as assigned_roles
            """.formatted(EFFECTIVE_STATUS);
    private static final String ACCOUNT_ORDER = "order by u.created_at desc, u.id desc";

    private final JdbcClient jdbc;

    AdminDirectory(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Page<UserSummary> users(boolean ordinary, String query, GlobalRole role, UserStatus status,
                            int page, int size, Instant now) {
        var where = new StringBuilder("where true\n");
        Map<String, Object> parameters = new HashMap<>();
        parameters.put("now", now.atOffset(ZoneOffset.UTC));
        if (ordinary) {
            where.append(ORDINARY_ACCOUNTS);
        }
        if (query != null && !query.isBlank()) {
            where.append("""
                    and (strpos(lower(u.username), lower(:query)) > 0
                         or strpos(lower(p.display_name), lower(:query)) > 0)
                    """);
            parameters.put("query", query.strip());
        }
        if (role != null) {
            where.append("""
                    and exists (select 1 from user_roles ur join roles r on r.id = ur.role_id
                                where ur.user_id = u.id and r.name = :role)
                    """);
            parameters.put("role", role.name());
        }
        if (status != null) {
            switch (status) {
                case ACTIVE -> where.append("""
                        and (u.status = 'ACTIVE' or (u.status = 'SUSPENDED' and u.suspended_until <= :now))
                        """);
                case SUSPENDED -> where.append("""
                        and u.status = 'SUSPENDED' and (u.suspended_until is null or u.suspended_until > :now)
                        """);
                default -> {
                    where.append("and u.status = :status\n");
                    parameters.put("status", status.name());
                }
            }
        }

        long total = jdbc.sql("select count(*) " + ACCOUNT_SOURCE + where)
                .params(parameters).query(Long.class).single();
        var items = jdbc.sql(ACCOUNT_COLUMNS + ACCOUNT_SOURCE + where + ACCOUNT_ORDER + " limit :size offset :offset")
                .params(parameters).param("size", size).param("offset", (long) page * size)
                .query((row, count) -> summary(row)).list();
        return new Page<>(items, page, size, total);
    }

    Optional<UserSummary> user(UUID userId, boolean ordinary, Instant now) {
        return jdbc.sql(ACCOUNT_COLUMNS + ACCOUNT_SOURCE + "where u.id = :id\n" + (ordinary ? ORDINARY_ACCOUNTS : ""))
                .param("id", userId).param("now", now.atOffset(ZoneOffset.UTC))
                .query((row, count) -> summary(row)).optional();
    }

    Overview overview(Instant now, List<AdminApi.AuditEvent> recentActivity, Long activePaidMemberships) {
        return jdbc.sql("""
                with accounts as (
                    select count(*) as total,
                           count(*) filter (where effective = 'ACTIVE') as active,
                           count(*) filter (where effective = 'PENDING_VERIFICATION') as pending,
                           count(*) filter (where effective in ('SUSPENDED', 'BANNED')) as restricted
                    from (select %s as effective from users u) statuses
                ), published as (
                    select c.id from creator_profiles c join users u on u.id = c.user_id
                    where %s
                ), cases as (
                    select count(*) filter (where status = 'OPEN') as open,
                        count(*) filter (where status = 'IN_REVIEW') as in_review,
                        count(*) filter (where status = 'RESOLVED') as recently_resolved
                    from moderation_cases
                    where status in ('OPEN', 'IN_REVIEW')
                        or (status = 'RESOLVED' and resolved_at >= :recent and resolved_at <= :now)
                )
                select accounts.*, cases.*,
                    (select count(*) from published) as published_creators,
                    (select count(*) from posts p join published c on c.id = p.creator_id
                        where p.status = 'PUBLISHED' and p.platform_hidden_at is null) as published_posts
                from accounts cross join cases
                """.formatted(EFFECTIVE_STATUS, CreatorVisibility.published("c", "u"))).param("now", now.atOffset(ZoneOffset.UTC))
                .param("recent", now.minus(30, ChronoUnit.DAYS).atOffset(ZoneOffset.UTC))
                .query((row, count) -> new Overview(row.getLong("total"), row.getLong("active"),
                        row.getLong("pending"), row.getLong("restricted"), row.getLong("published_creators"),
                        row.getLong("published_posts"), activePaidMemberships, row.getLong("open"),
                        row.getLong("in_review"), row.getLong("recently_resolved"), recentActivity)).single();
    }

    private static UserSummary summary(ResultSet row) throws SQLException {
        Array roles = row.getArray("assigned_roles");
        try {
            return new UserSummary(row.getObject("id", UUID.class), row.getString("username"),
                    row.getString("display_name"), UserStatus.valueOf(row.getString("status")),
                    Arrays.stream((String[]) roles.getArray()).map(GlobalRole::valueOf).collect(Collectors.toSet()),
                    row.getBoolean("verified"), row.getObject("created_at", OffsetDateTime.class).toInstant());
        } finally {
            roles.free();
        }
    }
}
