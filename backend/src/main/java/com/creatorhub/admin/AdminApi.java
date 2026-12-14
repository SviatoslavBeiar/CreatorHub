package com.creatorhub.admin;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.creatorhub.user.GlobalRole;
import com.creatorhub.user.UserStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class AdminApi {

    private AdminApi() {}

    public record Page<T>(List<T> items, int page, int size, long total) {
        public Page { items = List.copyOf(items); }
    }

    public record UserSummary(UUID id, String username, String displayName, UserStatus status,
                              Set<GlobalRole> roles, boolean emailVerified, Instant createdAt) {
        public UserSummary { roles = Set.copyOf(roles); }
    }

    public record UserDetail(UUID id, String username, String displayName, UserStatus status,
                             Set<GlobalRole> roles, boolean emailVerified, Instant createdAt,
                             List<Restriction> restrictions) {
        public UserDetail {
            roles = Set.copyOf(roles);
            restrictions = List.copyOf(restrictions);
        }

        static UserDetail from(UserSummary user, List<Restriction> restrictions) {
            return new UserDetail(user.id(), user.username(), user.displayName(), user.status(), user.roles(),
                    user.emailVerified(), user.createdAt(), restrictions);
        }
    }

    public record Roles(Set<GlobalRole> roles) {
        public Roles { roles = Set.copyOf(roles); }
    }

    public record RoleReplacement(@NotNull @Size(min = 1, max = 4) List<@NotBlank String> roles) {
        public RoleReplacement {
            if (roles != null) {
                roles = Collections.unmodifiableList(new ArrayList<>(roles));
            }
        }
    }

    public record Restriction(UUID id, RestrictionType type, String reason, UUID createdBy, Instant createdAt,
                              Instant expiresAt, UUID revokedBy, Instant revokedAt, RestrictionState state) {}

    public enum RestrictionType { SUSPENSION, BAN }

    public enum RestrictionState { ACTIVE, EXPIRED, REVOKED }

    public record Reason(@NotBlank @Size(min = 10, max = 500) String reason) {
        public Reason { reason = strip(reason); }
    }

    public record Suspension(@NotBlank @Size(min = 10, max = 500) String reason,
                             @NotNull Instant expiresAt) {
        public Suspension { reason = strip(reason); }
    }

    private static String strip(String value) {
        return value == null ? null : value.replaceAll("^\\p{IsWhite_Space}+|\\p{IsWhite_Space}+$", "");
    }

    public enum AuditAction {
        ADMIN_BOOTSTRAPPED, USER_ROLES_UPDATED, USER_SUSPENDED, USER_BANNED,
        USER_RESTORED, ACCOUNT_RESTRICTION_REVOKED, USER_DEACTIVATED, CREATOR_ONBOARDED,
        MODERATION_CASE_ASSIGNED, MODERATION_CASE_REVIEWED, MODERATION_CASE_RESOLVED, MODERATION_CASE_DISMISSED,
        PLATFORM_CONTENT_HIDDEN, PLATFORM_CONTENT_RESTORED
    }

    public record AuditEvent(UUID id, UUID actorId, AuditAction action, UUID targetId, Instant createdAt,
                             Map<String, Object> metadata) {
        public AuditEvent { metadata = Map.copyOf(metadata); }
    }

    public record Overview(long total, long active, long pendingVerification, long restricted,
                           long publishedCreators, long publishedPosts, Long activePaidMemberships,
                           long openCases, long inReviewCases, long recentlyResolvedCases,
                           List<AuditEvent> recentActivity) {
        public Overview { recentActivity = List.copyOf(recentActivity); }
    }

    public enum Availability { CURRENT, PARTIAL, UNAVAILABLE }

    public record FinancialOverview(LocalDate from, LocalDate to, Availability availability,
                                    Availability membershipAvailability, List<FinancialCurrency> currencies) {
        public FinancialOverview { currencies = List.copyOf(currencies); }
    }

    public record FinancialCurrency(String currency, String grossMinor, String platformFeesMinor,
                                    String afterPlatformFeesMinor, Long payments, Long activePaidMemberships) {}
}
