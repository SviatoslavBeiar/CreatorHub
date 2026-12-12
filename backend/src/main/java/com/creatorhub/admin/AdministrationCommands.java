package com.creatorhub.admin;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.creatorhub.admin.AdminApi.AuditAction;
import com.creatorhub.admin.AdminApi.Restriction;
import com.creatorhub.admin.AdminApi.RestrictionState;
import com.creatorhub.admin.AdminApi.RestrictionType;
import com.creatorhub.admin.AdminApi.RoleReplacement;
import com.creatorhub.admin.AdminApi.Suspension;
import com.creatorhub.admin.AdminApi.UserDetail;
import com.creatorhub.auth.AuthSessions;
import com.creatorhub.shared.outbox.DomainOutbox;
import com.creatorhub.shared.outbox.DomainOutbox.Kind;
import com.creatorhub.user.AccountAuthorityLock;
import com.creatorhub.user.GlobalRole;
import com.creatorhub.user.UserAccounts;
import com.creatorhub.user.UserAccounts.Account;
import com.creatorhub.user.UserStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class AdministrationCommands {

    private final AccountAuthorityLock writeLock;
    private final UserAccounts accounts;
    private final AuthSessions sessions;
    private final AccountRestrictionHistory restrictions;
    private final AdminAudit audit;
    private final AdministrationQueries queries;
    private final Clock clock;
    private final DomainOutbox outbox;

    AdministrationCommands(AccountAuthorityLock writeLock, UserAccounts accounts, AuthSessions sessions,
                           AccountRestrictionHistory restrictions, AdminAudit audit, AdministrationQueries queries,
                           Clock clock, DomainOutbox outbox) {
        this.writeLock = writeLock;
        this.accounts = accounts;
        this.sessions = sessions;
        this.restrictions = restrictions;
        this.audit = audit;
        this.queries = queries;
        this.clock = clock;
        this.outbox = outbox;
    }

    @PreAuthorize("hasRole('ADMIN')")
    public UserDetail replaceRoles(UUID targetId, RoleReplacement request) {
        Set<GlobalRole> replacement = requestedRoles(request);
        Account actor = lockActor(GlobalRole.ADMIN);
        Account target = lockTarget(targetId, actor, false);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        requireStatus(target, UserStatus.ACTIVE);
        if (target.roles().contains(GlobalRole.CREATOR) != replacement.contains(GlobalRole.CREATOR)) {
            throw AdminProblems.conflict("role_transition_invalid", "The CREATOR role is managed through creator onboarding.");
        }
        if (target.roles().contains(GlobalRole.ADMIN) && !replacement.contains(GlobalRole.ADMIN)) {
            preserveUsableAdministrator(target, now);
        }
        if (!target.roles().equals(replacement)) {
            accounts.replaceRoles(targetId, replacement);
            long revoked = sessions.revokeForAccount(targetId, now);
            audit.append(actor.id(), AuditAction.USER_ROLES_UPDATED, targetId, now,
                    roleChange(target.roles(), replacement, revoked));
        }
        return queries.detail(targetId, false, now);
    }

    @PreAuthorize("hasRole('ADMIN')")
    public UserDetail suspend(UUID targetId, Suspension request) {
        return suspend(targetId, request, false);
    }

    @PreAuthorize("hasRole('MODERATOR')")
    public UserDetail suspendOrdinaryUser(UUID targetId, Suspension request) {
        return suspend(targetId, request, true);
    }

    @PreAuthorize("hasRole('ADMIN')")
    public UserDetail ban(UUID targetId, String reason) {
        validateReason(reason);
        Account actor = lockActor(GlobalRole.ADMIN);
        Account target = lockTarget(targetId, actor, false);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (target.status() == UserStatus.SUSPENDED) {
            requireLiveRestriction(target, now, RestrictionType.SUSPENSION);
        } else {
            requireStatus(target, UserStatus.ACTIVE);
        }
        return restrict(actor, target, reason, now, null, RestrictionType.BAN);
    }

    @PreAuthorize("hasRole('ADMIN')")
    public UserDetail restore(UUID targetId, String reason) {
        validateReason(reason);
        Account actor = lockActor(GlobalRole.ADMIN);
        Account target = lockTarget(targetId, actor, false);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        RestrictionType type = switch (target.status()) {
            case SUSPENDED -> RestrictionType.SUSPENSION;
            case BANNED -> RestrictionType.BAN;
            default -> throw statusConflict();
        };
        Restriction restriction = requireLiveRestriction(target, now, type);
        restrictions.close(restriction.id(), actor.id(), now);
        accounts.setRestrictionStatus(targetId, UserStatus.ACTIVE, null);
        Map<String, Object> metadata = restrictionChange(target.status(), UserStatus.ACTIVE, reason,
                restriction.id(), restriction.expiresAt());
        audit.append(actor.id(), AuditAction.ACCOUNT_RESTRICTION_REVOKED, targetId, now, metadata);
        metadata.put("revokedSessions", sessions.revokeForAccount(targetId, now));
        audit.append(actor.id(), AuditAction.USER_RESTORED, targetId, now, metadata);
        outbox.append(Kind.ACCOUNT_RESTORED, targetId, null, null, targetId, restriction.id().toString(), now);
        return queries.detail(targetId, false, now);
    }

    private UserDetail suspend(UUID targetId, Suspension request, boolean ordinaryOnly) {
        validateReason(request.reason());
        Account actor = lockActor(ordinaryOnly ? GlobalRole.MODERATOR : GlobalRole.ADMIN);
        Account target = lockTarget(targetId, actor, ordinaryOnly);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        requireStatus(target, UserStatus.ACTIVE);
        int maximumDays = ordinaryOnly ? 7 : 90;
        Instant expires = request.expiresAt().truncatedTo(ChronoUnit.MICROS);
        if (!expires.isAfter(now) || expires.isAfter(now.plus(Duration.ofDays(maximumDays)))) {
            throw AdminProblems.invalid("suspension_expiry_invalid",
                    "Suspension must end in the future, at most " + maximumDays + " days from now.");
        }
        return restrict(actor, target, request.reason(), now, expires, RestrictionType.SUSPENSION);
    }

    private UserDetail restrict(Account actor, Account target, String reason, Instant now, Instant expires,
                                RestrictionType type) {
        preserveUsableAdministrator(target, now);
        boolean suspension = type == RestrictionType.SUSPENSION;
        UserStatus status = suspension ? UserStatus.SUSPENDED : UserStatus.BANNED;
        restrictions.unclosed(target.id(), now).ifPresent(current -> {
            restrictions.close(current.id(), actor.id(), now);
            if (current.state() == RestrictionState.ACTIVE) {
                audit.append(actor.id(), AuditAction.ACCOUNT_RESTRICTION_REVOKED, target.id(), now,
                        restrictionChange(target.status(), status, reason, current.id(), current.expiresAt()));
            }
        });
        UUID restriction = restrictions.create(target.id(), type, reason, actor.id(), now, expires);
        accounts.setRestrictionStatus(target.id(), status, expires);
        long revoked = sessions.revokeForAccount(target.id(), now);
        Map<String, Object> metadata = restrictionChange(target.status(), status, reason, restriction, expires);
        metadata.put("revokedSessions", revoked);
        audit.append(actor.id(), suspension ? AuditAction.USER_SUSPENDED : AuditAction.USER_BANNED,
                target.id(), now, metadata);
        outbox.append(Kind.ACCOUNT_RESTRICTED, target.id(), null, null, target.id(), restriction.toString(), now);
        return queries.detail(target.id(), false, now);
    }

    private Account lockActor(GlobalRole required) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof Jwt jwt)) {
            throw AdminProblems.invalidSession();
        }
        writeLock.acquire();
        UUID actorId = UUID.fromString(jwt.getSubject());
        UUID sessionId = UUID.fromString(jwt.getClaimAsString("sid"));
        Account actor = accounts.lock(actorId).filter(account -> account.status() == UserStatus.ACTIVE)
                .orElseThrow(AdminProblems::invalidSession);
        if (!sessions.active(actorId, sessionId)) {
            throw AdminProblems.invalidSession();
        }
        if (!actor.roles().contains(GlobalRole.ADMIN) && !actor.roles().contains(required)) {
            throw new AccessDeniedException("The current account lacks the required administrative authority.");
        }
        return actor;
    }

    private Account lockTarget(UUID targetId, Account actor, boolean ordinaryOnly) {
        Account target = accounts.lock(targetId)
                .filter(account -> !ordinaryOnly || account.roles().equals(Set.of(GlobalRole.USER)))
                .orElseThrow(AdminProblems::unavailableUser);
        if (actor.id().equals(targetId)) {
            throw AdminProblems.conflict("self_administration_forbidden", "You cannot administer your own account.");
        }
        return target;
    }

    private void preserveUsableAdministrator(Account target, Instant now) {
        if (target.status() == UserStatus.ACTIVE && target.roles().contains(GlobalRole.ADMIN)
                && accounts.usableAdminCount(now) <= 1) {
            throw AdminProblems.conflict("last_administrator", "At least one usable administrator must remain.");
        }
    }

    private Restriction requireLiveRestriction(Account target, Instant now, RestrictionType type) {
        return restrictions.unclosed(target.id(), now)
                .filter(record -> record.state() == RestrictionState.ACTIVE && record.type() == type)
                .orElseThrow(AdministrationCommands::statusConflict);
    }

    private static void requireStatus(Account target, UserStatus expected) {
        if (target.status() != expected) {
            throw statusConflict();
        }
    }

    private static RuntimeException statusConflict() {
        return AdminProblems.conflict("account_status_conflict", "This operation is unavailable for the current account state.");
    }

    private static Set<GlobalRole> requestedRoles(RoleReplacement request) {
        Set<GlobalRole> roles = EnumSet.noneOf(GlobalRole.class);
        for (String name : request.roles()) {
            GlobalRole role;
            try {
                role = GlobalRole.valueOf(name);
            } catch (IllegalArgumentException exception) {
                throw AdminProblems.invalid("validation_failed", "Provide valid, distinct role names.");
            }
            if (!roles.add(role)) {
                throw AdminProblems.invalid("validation_failed", "Provide valid, distinct role names.");
            }
        }
        if (!roles.contains(GlobalRole.USER)) {
            throw AdminProblems.conflict("role_transition_invalid", "Every account must retain the USER role.");
        }
        return roles;
    }

    private static void validateReason(String reason) {
        if (reason == null || reason.isBlank() || reason.length() < 10 || reason.length() > 500
                || reason.codePoints().anyMatch(Character::isISOControl)) {
            throw AdminProblems.invalid("validation_failed", "Provide a reason of 10 to 500 characters without control characters.");
        }
    }

    static Map<String, Object> roleChange(Set<GlobalRole> oldRoles, Set<GlobalRole> newRoles, long revoked) {
        return Map.of("previousRoles", oldRoles.stream().sorted().toList(),
                "newRoles", newRoles.stream().sorted().toList(), "revokedSessions", revoked);
    }

    private static Map<String, Object> restrictionChange(UserStatus before, UserStatus after, String reason,
                                                         UUID id, Instant expires) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("previousStatus", before);
        metadata.put("newStatus", after);
        metadata.put("reason", reason);
        metadata.put("restrictionId", id);
        if (expires != null) {
            metadata.put("expiresAt", expires.toString());
        }
        return metadata;
    }
}
