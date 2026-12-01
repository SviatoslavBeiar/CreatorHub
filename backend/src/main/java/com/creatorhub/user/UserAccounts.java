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

import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class UserAccounts {
    private final UserRepository users;
    private final RoleRepository roles;
    private final UserProfileRepository profiles;
    private final EntityManager entityManager;

    public UserAccounts(UserRepository users, RoleRepository roles, UserProfileRepository profiles,
                        EntityManager entityManager) {
        this.users = users;
        this.roles = roles;
        this.profiles = profiles;
        this.entityManager = entityManager;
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
        return snapshot(user, displayName);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void activate(UUID id) {
        users.findById(id).orElseThrow().activate();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void changePassword(UUID id, String hash) {
        users.findById(id).orElseThrow().changePassword(hash);
    }

    private Account snapshot(UserAccount entity) {
        String display = profiles.findByUserId(entity.getId()).map(UserProfile::getDisplayName)
                .orElseGet(entity::getUsername);
        return snapshot(entity, display);
    }

    private static Account snapshot(UserAccount user, String displayName) {
        return new Account(user.getId(), user.getEmail(), user.getUsername(), displayName, user.getPasswordHash(),
                user.getRoles(), user.getStatus(), user.getCreatedAt());
    }

    public record Account(UUID id, String email, String username, String displayName, String passwordHash,
                          Set<GlobalRole> roles, UserStatus status, Instant createdAt) {
        @Override
        public String toString() {
            return "Account[id=" + id + "]";
        }
    }
}
