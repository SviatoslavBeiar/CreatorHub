package com.creatorhub.moderation;

import com.creatorhub.admin.AdminApi.Page;
import com.creatorhub.auth.AuthSessions;
import com.creatorhub.moderation.ModerationApi.ActionKind;
import com.creatorhub.moderation.ModerationApi.CaseDetail;
import com.creatorhub.moderation.ModerationApi.CaseStatus;
import com.creatorhub.moderation.ModerationApi.CaseSummary;
import com.creatorhub.moderation.ModerationApi.Category;
import com.creatorhub.moderation.ModerationApi.Effect;
import com.creatorhub.moderation.ModerationApi.ReportReceipt;
import com.creatorhub.moderation.ModerationApi.StaffAction;
import com.creatorhub.moderation.ModerationApi.SubmitReport;
import com.creatorhub.moderation.ModerationApi.TargetType;
import com.creatorhub.moderation.ModerationStore.StoredCase;
import com.creatorhub.shared.audit.AccountAuditWriter;
import com.creatorhub.shared.exception.ApiProblem;
import com.creatorhub.user.AccountAuthorityLock;
import com.creatorhub.user.GlobalRole;
import com.creatorhub.user.UserAccounts;
import com.creatorhub.user.UserStatus;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
class ModerationCases {
    private static final Duration REPORT_INTERVAL = Duration.ofHours(1);
    private static final int REPORT_LIMIT = 20;
    private static final int MAX_ACTIONS = 100;
    private static final Instant EARLIEST = Instant.parse("0001-01-01T00:00:00Z");
    private static final Instant LATEST = Instant.parse("9999-12-31T23:59:59.999999Z");
    private final ModerationStore store;
    private final ModerationTargets targets;
    private final ModerationNotices notices;
    private final UserAccounts accounts;
    private final AuthSessions sessions;
    private final AccountAuthorityLock authority;
    private final AccountAuditWriter audit;
    private final Clock clock;

    ModerationCases(ModerationStore store, ModerationTargets targets, ModerationNotices notices, UserAccounts accounts,
                    AuthSessions sessions, AccountAuthorityLock authority, AccountAuditWriter audit, Clock clock) {
        this.store = store;
        this.targets = targets;
        this.notices = notices;
        this.accounts = accounts;
        this.sessions = sessions;
        this.authority = authority;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    @PreAuthorize("isAuthenticated()")
    public ReportReceipt submit(Jwt jwt, SubmitReport report) {
        if (report.explanation() != null && report.explanation().codePoints()
                .anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\t')) {
            throw invalid("validation_failed", "Use plain text without control characters in the explanation.");
        }
        UserAccounts.Account reporter = lockAccount(jwt);
        Instant now = now();
        if (store.recentReportCount(reporter.id(), now.minus(REPORT_INTERVAL)) >= REPORT_LIMIT) {
            throw new ApiProblem(HttpStatus.TOO_MANY_REQUESTS, "report_rate_limited",
                    "Too many reports were submitted recently. Try again later.", REPORT_INTERVAL);
        }
        boolean userReport = report.targetType() == TargetType.USER;
        if (userReport != (report.targetUsername() != null) || userReport == (report.targetId() != null)) {
            throw invalid("validation_failed", "Use the public username for a user report or the resource ID for other reports.");
        }
        UUID targetId = userReport ? targets.userTarget(report.targetUsername()) : report.targetId();
        UUID owner = targets.requireReportable(jwt, report.targetType(), targetId);
        UUID caseId = store.openCase(report.targetType(), targetId, owner, now);
        // A staff transaction may have changed a target while intake waited for the active case row.
        targets.requireReportable(jwt, report.targetType(), targetId);
        return store.insertReport(caseId, reporter.id(), report, now).orElseThrow(() ->
                new ApiProblem(HttpStatus.CONFLICT, "duplicate_report",
                        "A report from your account is already under review for this resource."));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    @PreAuthorize("isAuthenticated()")
    public Page<ReportReceipt> history(Jwt jwt, int page, int size) {
        pagination(page, size);
        return store.history(UUID.fromString(jwt.getSubject()), page, size);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    @PreAuthorize("hasRole('MODERATOR')")
    public Page<CaseSummary> queue(Jwt jwt, CaseStatus status, TargetType type, Category category,
                                  Instant from, Instant to, String query, int page, int size) {
        pagination(page, size);
        validateDates(from, to);
        Staff actor = readStaff(jwt);
        return store.queue(status, type, category, from, to, identifier(query), actor.id(), actor.admin(), page, size);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    @PreAuthorize("hasRole('MODERATOR')")
    public CaseDetail details(Jwt jwt, UUID id, int reportPage, int reportSize) {
        pagination(reportPage, reportSize);
        Staff actor = readStaff(jwt);
        return details(find(id, actor, false), actor, reportPage, reportSize);
    }

    @Transactional
    @PreAuthorize("hasRole('MODERATOR')")
    public CaseDetail assign(Jwt jwt, UUID id, UUID assigneeId) {
        Staff actor = lockStaff(jwt);
        CaseSummary current = find(id, actor, true).summary();
        requireAction(current, actor, StaffAction.ASSIGN);
        UUID assignee = assigneeId == null ? actor.id() : assigneeId;
        if (!assignee.equals(actor.id())) {
            if (!actor.admin()) throw new AccessDeniedException("Only administrators can assign another staff member.");
            var roles = accounts.activeRoles(assignee).orElse(Set.of());
            if (!isStaff(roles) || assignee.equals(current.ownerId())
                    || (!roles.contains(GlobalRole.ADMIN) && isPrivilegedTarget(current))) {
                throw invalid("validation_failed", "Choose an eligible active staff member.");
            }
        }
        if (assignee.equals(current.assigneeId())) throw conflict();
        Instant at = now();
        store.assign(id, assignee);
        record(current, actor, ActionKind.ASSIGNED, null, assignee, CaseStatus.IN_REVIEW, at);
        if (current.status() == CaseStatus.OPEN) {
            record(current, actor, ActionKind.REVIEWED, null, null, CaseStatus.IN_REVIEW, at);
        }
        return details(find(id, actor, false), actor, 0, 20);
    }

    @Transactional
    @PreAuthorize("hasRole('MODERATOR')")
    public CaseDetail resolve(Jwt jwt, UUID id, String reason, Effect effect) {
        return close(jwt, id, reason, false, effect == Effect.HIDE);
    }

    @Transactional
    @PreAuthorize("hasRole('MODERATOR')")
    public CaseDetail dismiss(Jwt jwt, UUID id, String reason) {
        return close(jwt, id, reason, true, false);
    }

    @Transactional
    @PreAuthorize("hasRole('MODERATOR')")
    public CaseDetail restore(Jwt jwt, UUID id, String reason) {
        validateReason(reason);
        Staff actor = lockStaff(jwt);
        CaseSummary current = find(id, actor, true).summary();
        requireAction(current, actor, StaffAction.RESTORE);
        Instant at = now();
        targets.setHidden(current.targetType(), current.targetId(), false, at);
        store.restore(id);
        record(current, actor, ActionKind.RESTORED, reason, null, current.status(), at);
        notices.visibility(id, current.ownerId(), false, at);
        return details(find(id, actor, false), actor, 0, 20);
    }

    private CaseDetail close(Jwt jwt, UUID id, String reason, boolean dismissed, boolean hidden) {
        validateReason(reason);
        Staff actor = lockStaff(jwt);
        CaseSummary current = find(id, actor, true).summary();
        requireAction(current, actor, dismissed ? StaffAction.DISMISS : StaffAction.RESOLVE);
        Instant at = now();
        CaseStatus status = dismissed ? CaseStatus.DISMISSED : CaseStatus.RESOLVED;
        if (hidden) {
            requireAction(current, actor, StaffAction.HIDE);
            targets.setHidden(current.targetType(), current.targetId(), true, at);
            record(current, actor, ActionKind.HIDDEN, reason, null, status, at);
            notices.visibility(id, current.ownerId(), true, at);
        }
        store.resolve(id, status, reason, hidden, at);
        record(current, actor, dismissed ? ActionKind.DISMISSED : ActionKind.RESOLVED, reason, null, status, at);
        notices.closed(id, dismissed, at);
        return details(find(id, actor, false), actor, 0, 20);
    }

    private void record(CaseSummary before, Staff actor, ActionKind kind, String reason, UUID assignee,
                        CaseStatus status, Instant at) {
        boolean assignment = kind == ActionKind.ASSIGNED;
        store.action(before.id(), actor.id(), kind, reason, assignment ? before.assigneeId() : null, assignee, at);
        String action = switch (kind) {
            case HIDDEN -> "PLATFORM_CONTENT_HIDDEN";
            case RESTORED -> "PLATFORM_CONTENT_RESTORED";
            default -> "MODERATION_CASE_" + kind.name();
        };
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("caseId", before.id());
        metadata.put("targetType", before.targetType());
        metadata.put("targetId", before.targetId());
        metadata.put("previousStatus", before.status());
        metadata.put("newStatus", status);
        if (kind == ActionKind.HIDDEN || kind == ActionKind.RESTORED) {
            metadata.put("previouslyRestricted", before.platformRestricted());
            metadata.put("restricted", kind == ActionKind.HIDDEN);
        }
        if (reason != null) metadata.put("reason", reason);
        if (assignee != null) metadata.put("assigneeId", assignee);
        if (assignment && before.assigneeId() != null) metadata.put("previousAssigneeId", before.assigneeId());
        audit.append(actor.id(), action, before.ownerId(), at, metadata);
    }

    private StoredCase find(UUID id, Staff actor, boolean lock) {
        return store.find(id, actor.id(), actor.admin(), lock).orElseThrow(() ->
                new ApiProblem(HttpStatus.NOT_FOUND, "moderation_case_not_found", "The moderation case is unavailable."));
    }

    private CaseDetail details(StoredCase current, Staff actor, int page, int size) {
        var summary = current.summary();
        var actions = store.actions(summary.id(), MAX_ACTIONS + 1);
        boolean truncated = actions.size() > MAX_ACTIONS;
        return new CaseDetail(summary, current.resolutionReason(), store.reports(summary, page, size),
                truncated ? actions.subList(0, MAX_ACTIONS) : actions, truncated, allowed(summary, actor));
    }

    private static List<StaffAction> allowed(CaseSummary current, Staff actor) {
        if (current.status() == CaseStatus.OPEN) return List.of(StaffAction.ASSIGN);
        boolean canDecide = actor.admin() || actor.id().equals(current.assigneeId());
        boolean canHide = switch (current.targetType()) {
            case POST, COMMENT -> true;
            case CREATOR -> actor.admin();
            case USER -> false;
        };
        if (current.status() == CaseStatus.IN_REVIEW) {
            var actions = new ArrayList<StaffAction>();
            if (actor.admin()) actions.add(StaffAction.ASSIGN);
            if (canDecide) {
                actions.add(StaffAction.RESOLVE);
                actions.add(StaffAction.DISMISS);
                if (canHide) actions.add(StaffAction.HIDE);
            }
            return actions;
        }
        return current.platformRestricted() && canDecide && canHide ? List.of(StaffAction.RESTORE) : List.of();
    }

    private static void requireAction(CaseSummary current, Staff actor, StaffAction action) {
        if (!allowed(current, actor).contains(action)) throw conflict();
    }

    private Staff readStaff(Jwt jwt) {
        UUID id = UUID.fromString(jwt.getSubject());
        return verifyStaff(id, accounts.activeRoles(id).orElse(Set.of()));
    }

    private Staff lockStaff(Jwt jwt) {
        authority.acquire();
        UserAccounts.Account actor = lockAccount(jwt);
        return verifyStaff(actor.id(), actor.roles());
    }

    private UserAccounts.Account lockAccount(Jwt jwt) {
        UUID id = UUID.fromString(jwt.getSubject());
        var account = accounts.lock(id).filter(current -> current.status() == UserStatus.ACTIVE)
                .orElseThrow(ModerationCases::invalidSession);
        if (!sessions.active(id, UUID.fromString(jwt.getClaimAsString("sid")))) throw invalidSession();
        return account;
    }

    private static Staff verifyStaff(UUID id, Set<GlobalRole> roles) {
        if (!isStaff(roles)) throw new AccessDeniedException("Current staff authority is required.");
        return new Staff(id, roles.contains(GlobalRole.ADMIN));
    }

    private boolean isPrivilegedTarget(CaseSummary current) {
        var roles = accounts.findById(current.ownerId()).map(UserAccounts.Account::roles).orElse(Set.of());
        return isStaff(roles) || current.targetType() == TargetType.USER && roles.contains(GlobalRole.CREATOR);
    }

    private static boolean isStaff(Set<GlobalRole> roles) {
        return roles.contains(GlobalRole.ADMIN) || roles.contains(GlobalRole.MODERATOR);
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static void validateReason(String reason) {
        if (reason == null || reason.isBlank() || reason.length() < 10 || reason.length() > 500
                || reason.codePoints().anyMatch(Character::isISOControl)) {
            throw invalid("validation_failed", "Provide a reason of 10 to 500 characters without control characters.");
        }
    }

    private static void pagination(int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw invalid("invalid_pagination", "Use a zero-based page and a page size from 1 to 100.");
        }
    }

    private static void validateDates(Instant from, Instant to) {
        if (invalidDate(from) || invalidDate(to) || (from != null && to != null && !from.isBefore(to))) {
            throw invalid("invalid_date_range", "Provide a valid case date range.");
        }
    }

    private static boolean invalidDate(Instant instant) {
        return instant != null && (instant.isBefore(EARLIEST) || instant.isAfter(LATEST));
    }

    private static UUID identifier(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            UUID id = UUID.fromString(value.strip());
            if (id.toString().equalsIgnoreCase(value.strip())) return id;
        } catch (IllegalArgumentException ignored) {
            // Use one problem for all malformed identifiers.
        }
        throw invalid("validation_failed", "Search by a complete case, target or owner UUID.");
    }

    private static ApiProblem invalid(String code, String message) {
        return new ApiProblem(HttpStatus.BAD_REQUEST, code, message);
    }

    private static ApiProblem invalidSession() {
        return new ApiProblem(HttpStatus.UNAUTHORIZED, "invalid_session", "A valid session is required.");
    }

    private static ApiProblem conflict() {
        return new ApiProblem(HttpStatus.CONFLICT, "moderation_case_conflict", "This case action is no longer available.");
    }

    private record Staff(UUID id, boolean admin) {}
}
