package com.creatorhub.admin;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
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

    Overview overview(Instant now, List<AdminApi.AuditEvent> recentActivity) {
        return jdbc.sql("""
                select count(*) as total,
                       count(*) filter (where effective = 'ACTIVE') as active,
                       count(*) filter (where effective = 'PENDING_VERIFICATION') as pending,
                       count(*) filter (where effective in ('SUSPENDED', 'BANNED')) as restricted
                from (select %s as effective from users u) accounts
                """.formatted(EFFECTIVE_STATUS)).param("now", now.atOffset(ZoneOffset.UTC))
                .query((row, count) -> new Overview(row.getLong("total"), row.getLong("active"),
                        row.getLong("pending"), row.getLong("restricted"), recentActivity)).single();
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
