package com.creatorhub.admin;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import com.creatorhub.admin.AdminApi.AuditAction;
import com.creatorhub.admin.AdminApi.AuditEvent;
import com.creatorhub.admin.AdminApi.Overview;
import com.creatorhub.admin.AdminApi.Page;
import com.creatorhub.admin.AdminApi.Roles;
import com.creatorhub.admin.AdminApi.UserDetail;
import com.creatorhub.admin.AdminApi.UserSummary;
import com.creatorhub.billing.entitlement.PaidMembershipEntitlements;
import com.creatorhub.user.GlobalRole;
import com.creatorhub.user.UserStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class AdministrationQueries {

    private static final Instant EARLIEST_FILTER = Instant.parse("0001-01-01T00:00:00Z");
    private static final Instant LATEST_FILTER = Instant.parse("9999-12-31T23:59:59.999999Z");

    private final AdminDirectory directory;
    private final AccountRestrictionHistory restrictions;
    private final AdminAudit audit;
    private final PaidMembershipEntitlements entitlements;
    private final Clock clock;
    private final int maximumPageSize;

    AdministrationQueries(AdminDirectory directory, AccountRestrictionHistory restrictions, AdminAudit audit,
                          PaidMembershipEntitlements entitlements,
                          Clock clock, @Value("${creatorhub.authorization.max-page-size:100}") int maximumPageSize) {
        if (maximumPageSize < 1 || maximumPageSize > 1_000) {
            throw new IllegalArgumentException("The administration maximum page size must be between 1 and 1000.");
        }
        this.directory = directory;
        this.restrictions = restrictions;
        this.audit = audit;
        this.entitlements = entitlements;
        this.clock = clock;
        this.maximumPageSize = maximumPageSize;
    }

    @PreAuthorize("hasRole('ADMIN')")
    public Page<UserSummary> users(String query, GlobalRole role, UserStatus status, int page, Integer size) {
        return directory.users(false, query, role, status, page, pageSize(page, size), clock.instant());
    }

    @PreAuthorize("hasRole('MODERATOR')")
    public Page<UserSummary> ordinaryUsers(String query, UserStatus status, int page, Integer size) {
        return directory.users(true, query, null, status, page, pageSize(page, size), clock.instant());
    }

    @PreAuthorize("hasRole('ADMIN')")
    public UserDetail user(UUID id) {
        return detail(id, false, clock.instant());
    }

    @PreAuthorize("hasRole('MODERATOR')")
    public UserDetail ordinaryUser(UUID id) {
        return detail(id, true, clock.instant());
    }

    @PreAuthorize("hasRole('ADMIN')")
    public Roles roles(UUID id) {
        return new Roles(directory.user(id, false, clock.instant()).orElseThrow(AdminProblems::unavailableUser).roles());
    }

    @PreAuthorize("hasRole('ADMIN')")
    public Overview overview() {
        Instant now = clock.instant();
        Long currentMemberships = entitlements.platformCoverage(now)
                .map(Map::values).map(counts -> counts.stream().mapToLong(Long::longValue).sum()).orElse(null);
        return directory.overview(now, audit.events(null, null, null, null, null, 0, 5).items(), currentMemberships);
    }

    @PreAuthorize("hasRole('ADMIN')")
    public Page<AuditEvent> audit(AuditAction action, UUID actorId, UUID targetId, Instant from, Instant to,
                                  int page, Integer size) {
        int boundedSize = pageSize(page, size);
        if (invalidDate(from) || invalidDate(to) || (from != null && to != null && !from.isBefore(to))) {
            throw AdminProblems.invalid("invalid_date_range", "Provide a valid audit log date range.");
        }
        return audit.events(action, actorId, targetId, from, to, page, boundedSize);
    }

    UserDetail detail(UUID id, boolean ordinary, Instant now) {
        UserSummary user = directory.user(id, ordinary, now).orElseThrow(AdminProblems::unavailableUser);
        return UserDetail.from(user, restrictions.forUser(id, now));
    }

    private int pageSize(int page, Integer requested) {
        int size = requested == null ? Math.min(20, maximumPageSize) : requested;
        if (page < 0 || size < 1 || size > maximumPageSize) {
            throw AdminProblems.invalid("invalid_pagination", "Use a zero-based page and a page size within the configured maximum.");
        }
        return size;
    }

    private static boolean invalidDate(Instant date) {
        return date != null && (date.isBefore(EARLIEST_FILTER) || date.isAfter(LATEST_FILTER));
    }
}
