package com.creatorhub.creator;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.creatorhub.creator.CreatorInputs.Onboarding;
import com.creatorhub.creator.CreatorInputs.Patch;
import com.creatorhub.creator.CreatorProfile.PublicationStatus;
import com.creatorhub.creator.CreatorResponses.Category;
import com.creatorhub.creator.CreatorResponses.OnboardingStatus;
import com.creatorhub.creator.CreatorResponses.Overview;
import com.creatorhub.creator.CreatorResponses.OwnerCreator;
import com.creatorhub.shared.audit.AccountAuditWriter;
import com.creatorhub.user.AccountAuthorityLock;
import com.creatorhub.user.GlobalRole;
import com.creatorhub.user.UserAccounts;
import org.postgresql.util.PSQLException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class CreatorProfiles {

    private final CreatorStorage storage;
    private final CreatorDiscovery discovery;
    private final CreatorAccess access;
    private final UserAccounts accounts;
    private final AccountAuthorityLock authorityLock;
    private final AccountAuditWriter audit;
    private final Clock clock;

    CreatorProfiles(CreatorStorage storage, CreatorDiscovery discovery, CreatorAccess access, UserAccounts accounts,
                    AccountAuthorityLock authorityLock, AccountAuditWriter audit, Clock clock) {
        this.storage = storage;
        this.discovery = discovery;
        this.access = access;
        this.accounts = accounts;
        this.authorityLock = authorityLock;
        this.audit = audit;
        this.clock = clock;
    }

    @PreAuthorize("isAuthenticated()")
    @Transactional(readOnly = true)
    public OnboardingStatus onboardingStatus(Jwt jwt) {
        return new OnboardingStatus(storage.exists(CreatorAccess.userId(jwt)) ? "COMPLETED" : "ELIGIBLE",
                CreatorInputs.RULES_VERSION);
    }

    @PreAuthorize("isAuthenticated()")
    @Transactional
    public OwnerCreator onboard(Jwt jwt, Onboarding request) {
        authorityLock.acquire();
        var account = access.lockActive(jwt);
        if (storage.exists(account.id())) {
            throw profileExists();
        }
        Instant now = now();
        UUID creatorId = UUID.randomUUID();
        List<Category> categories = storage.requestedCategories(request.categorySlugs());
        try {
            storage.create(creatorId, account.id(), request, now);
        } catch (DataIntegrityViolationException exception) {
            if (constraint(exception, "uq_creator_profiles_user_id")) {
                throw profileExists();
            }
            throw slugConflict(exception);
        }
        storage.replaceCategories(creatorId, categories);

        Set<GlobalRole> replacement = EnumSet.of(GlobalRole.USER, GlobalRole.CREATOR);
        replacement.addAll(account.roles());
        accounts.replaceRoles(account.id(), replacement);
        audit.append(account.id(), "CREATOR_ONBOARDED", account.id(), now,
                Map.of("creatorId", creatorId.toString(), "rulesVersion", CreatorInputs.RULES_VERSION,
                        "previousRoles", account.roles().stream().sorted().toList(), "newRoles", replacement.stream().sorted().toList()));
        return owner(account.id(), now);
    }

    @PreAuthorize("hasRole('CREATOR')")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public OwnerCreator current(Jwt jwt) {
        return owner(CreatorAccess.userId(jwt), now());
    }

    @PreAuthorize("hasRole('CREATOR')")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Overview overview(Jwt jwt) {
        Instant now = now();
        CreatorProfile profile = profile(CreatorAccess.userId(jwt), now);
        return new Overview(profile.publicationStatus(), profile.publishedAt(), discovery.followerCount(profile.id(), now),
                profile.missingFields(storage.categoriesFor(profile.id())));
    }

    @PreAuthorize("hasRole('CREATOR')")
    @Transactional
    public OwnerCreator edit(Jwt jwt, Patch patch) {
        UUID owner = access.lockOwner(jwt);
        Instant now = now();
        CreatorProfile profile = profile(owner, now).edit(patch, now);
        List<Category> categories = patch.categorySlugs() == null
                ? storage.categoriesFor(profile.id()) : storage.requestedCategories(patch.categorySlugs());
        if (profile.publicationStatus() == PublicationStatus.PUBLISHED) {
            profile.requireReady(categories);
        }
        try {
            storage.edit(profile);
        } catch (DataIntegrityViolationException exception) {
            throw slugConflict(exception);
        }
        if (patch.categorySlugs() != null) {
            storage.replaceCategories(profile.id(), categories);
        }
        if (patch.socialLinks() != null) {
            storage.replaceLinks(profile.id(), patch.socialLinks(), now);
        }
        return owner(owner, now);
    }

    @PreAuthorize("hasRole('CREATOR')")
    @Transactional
    public OwnerCreator publish(Jwt jwt) {
        UUID owner = access.lockOwner(jwt);
        Instant now = now();
        CreatorProfile profile = profile(owner, now);
        if (profile.publicationStatus() != PublicationStatus.PUBLISHED) {
            profile.requireReady(storage.categoriesFor(profile.id()));
            storage.publish(profile.id(), now);
        }
        return owner(owner, now);
    }

    @PreAuthorize("hasRole('CREATOR')")
    @Transactional
    public OwnerCreator unpublish(Jwt jwt) {
        UUID owner = access.lockOwner(jwt);
        Instant now = now();
        CreatorProfile profile = profile(owner, now);
        if (profile.publicationStatus() == PublicationStatus.DRAFT) {
            throw CreatorProblems.conflict("creator_not_ready", "Publish this draft before unpublishing it.");
        }
        if (profile.publicationStatus() == PublicationStatus.PUBLISHED) {
            storage.unpublish(profile.id(), now);
        }
        return owner(owner, now);
    }

    private OwnerCreator owner(UUID owner, Instant now) {
        CreatorProfile profile = profile(owner, now);
        return OwnerCreator.from(profile, storage.categoriesFor(profile.id()), discovery.followerCount(profile.id(), now),
                storage.links(profile.id()));
    }

    private CreatorProfile profile(UUID owner, Instant now) {
        return storage.findOwner(owner, now).orElseThrow(CreatorProblems::unavailable);
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static RuntimeException profileExists() {
        return CreatorProblems.conflict("creator_exists", "This account already has a creator profile.");
    }

    private static RuntimeException slugConflict(DataIntegrityViolationException exception) {
        return constraint(exception, "ux_creator_profiles_slug_lower")
                ? CreatorProblems.conflict("creator_slug_unavailable", "This creator slug is unavailable.") : exception;
    }

    private static boolean constraint(DataIntegrityViolationException exception, String constraint) {
        return exception.getMostSpecificCause() instanceof PSQLException sql && sql.getServerErrorMessage() != null
                && constraint.equals(sql.getServerErrorMessage().getConstraint());
    }
}
