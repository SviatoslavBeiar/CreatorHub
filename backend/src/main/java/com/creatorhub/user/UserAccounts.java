package com.creatorhub.user;

import com.creatorhub.user.entity.UserAccount;
import com.creatorhub.user.entity.UserProfile;
import com.creatorhub.user.repository.RoleRepository;
import com.creatorhub.user.repository.UserProfileRepository;
import com.creatorhub.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@Transactional(readOnly = true)
public class UserAccounts {
    private final UserRepository users;
    private final RoleRepository roles;
    private final UserProfileRepository profiles;
    private final EntityManager entityManager;
    private final Clock clock;

    public UserAccounts(UserRepository users, RoleRepository roles, UserProfileRepository profiles,
                        EntityManager entityManager, Clock clock) {
        this.users = users;
        this.roles = roles;
        this.profiles = profiles;
        this.entityManager = entityManager;
        this.clock = clock;
    }

    public Optional<Account> findByEmail(String email) {
        return users.findByEmail(email).map(this::snapshot);
    }

    public boolean usernameTaken(String username) {
        return users.findByUsername(username).isPresent();
    }

    public Optional<Account> findById(UUID id) {
        return users.findById(id).map(this::snapshot);
    }

    public Optional<Set<GlobalRole>> activeRoles(UUID id) {
        var rows = users.activeRoles(id, databaseNow());
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(rows.stream().map(UserRepository.ActiveRole::getRole)
                .filter(Objects::nonNull).collect(Collectors.toUnmodifiableSet()));
    }

    public boolean isActive(UUID id) {
        return users.isActive(id, databaseNow());
    }

    private Instant databaseNow() {
        // PostgreSQL stores suspension deadlines with microsecond precision.
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Account> lock(UUID id) {
        return users.findById(id).map(user -> {
            entityManager.refresh(user, LockModeType.PESSIMISTIC_WRITE);
            return snapshot(user);
        });
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Account create(String email, String username, String displayName, String passwordHash) {
        var role = roles.findByName(GlobalRole.USER).orElseThrow();
        UserAccount user = users.saveAndFlush(UserAccount.register(email, username, passwordHash, role));
        profiles.save(new UserProfile(user, displayName, null));
        return snapshot(user, displayName, null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void activate(UUID id) {
        users.findById(id).orElseThrow().activate();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void changePassword(UUID id, String hash) {
        users.findById(id).orElseThrow().changePassword(hash);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void deactivate(UUID id, Instant now) {
        users.findById(id).orElseThrow().deactivate(now);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void replaceRoles(UUID id, Set<GlobalRole> replacement) {
        var assignment = roles.findByNameIn(replacement);
        if (assignment.size() != replacement.size()) {
            throw new IllegalStateException("Global role seeds are incomplete.");
        }
        users.findById(id).orElseThrow().replaceRoles(assignment);
        entityManager.flush();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void setRestrictionStatus(UUID id, UserStatus status, Instant endsAt) {
        users.findById(id).orElseThrow().setRestrictionStatus(status, endsAt);
        entityManager.flush();
    }

    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public long usableAdminCount(Instant now) {
        return users.countUsableAdmins(now);
    }

    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public boolean hasAnyAdmin() {
        return users.hasAnyAdmin();
    }

    private Account snapshot(UserAccount entity) {
        var profile = profiles.findByUserId(entity.getId());
        return snapshot(entity, profile.map(UserProfile::getDisplayName).orElseGet(entity::getUsername),
                profile.map(UserProfile::getAvatarId).orElse(null));
    }

    private Account snapshot(UserAccount user, String displayName, UUID avatarId) {
        return new Account(user.getId(), user.getEmail(), user.getUsername(), displayName, user.getPasswordHash(),
                user.getRoles(), user.effectiveStatus(clock.instant()), user.getCreatedAt(), ProfileAccess.mediaUrl(avatarId));
    }

    public record Account(UUID id, String email, String username, String displayName, String passwordHash,
                          Set<GlobalRole> roles, UserStatus status, Instant createdAt, String avatarUrl) {
        @Override
        public String toString() {
            return "Account[id=" + id + "]";
        }
    }
}
