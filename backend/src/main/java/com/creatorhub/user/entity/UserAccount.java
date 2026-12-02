package com.creatorhub.user.entity;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.creatorhub.user.GlobalRole;
import com.creatorhub.user.UserStatus;
import com.creatorhub.user.UsernamePolicy;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

@Entity
@Table(name = "users")
@EntityListeners(AuditingEntityListener.class)
public class UserAccount {

    private static final Pattern EMAIL = Pattern.compile("[^@\\p{IsWhite_Space}]+@[^@\\p{IsWhite_Space}]+");
    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9_]{3,32}");
    private static final Pattern ENCODED_HASH =
            Pattern.compile("(?:\\{[A-Za-z0-9][A-Za-z0-9@._-]*}|\\$[A-Za-z0-9][A-Za-z0-9-]*\\$)[!-~]{16,}");

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, length = 254)
    private String email;

    @Column(nullable = false, length = 32)
    private String username;

    @Column(name = "password_hash", nullable = false, length = 255)
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private UserStatus status;

    @Column(name = "suspended_until")
    private Instant suspendedUntil;

    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @LastModifiedDate
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @OneToMany(mappedBy = "user", cascade = {CascadeType.PERSIST, CascadeType.MERGE}, orphanRemoval = true)
    private List<UserRole> roleAssignments = new ArrayList<>();

    protected UserAccount() {}

    private UserAccount(String email, String username, String passwordHash) {
        this.email = email;
        this.username = username;
        this.passwordHash = passwordHash;
        this.status = UserStatus.PENDING_VERIFICATION;
    }

    public static UserAccount register(String email, String username, String passwordHash, Role userRole) {
        if (Objects.requireNonNull(userRole, "A seeded USER role is required.").getName() != GlobalRole.USER) {
            throw new IllegalArgumentException("Only the USER role can be assigned at registration.");
        }
        if (email == null || email.codePointCount(0, email.length()) > 254 || !EMAIL.matcher(email).matches()) {
            throw new IllegalArgumentException("An email address without whitespace is required.");
        }
        if (username == null || !USERNAME.matcher(username).matches()) {
            throw new IllegalArgumentException("A username must use 3 to 32 ASCII letters, digits or underscores.");
        }
        UserAccount user = new UserAccount(email, username, validatedHash(passwordHash));
        user.grantRole(userRole);
        return user;
    }

    public void activate() {
        if (status != UserStatus.PENDING_VERIFICATION) {
            throw new IllegalStateException("Only pending accounts can be verified.");
        }
        status = UserStatus.ACTIVE;
    }

    public void changePassword(String encodedPassword) {
        passwordHash = validatedHash(encodedPassword);
    }

    public void rename(String normalized) {
        if (!UsernamePolicy.isAssignable(normalized)) {
            throw new IllegalArgumentException("Invalid username assignment.");
        }
        username = normalized;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    private static String validatedHash(String hash) {
        if (hash == null || hash.length() > 255 || hash.regionMatches(true, 0, "{noop}", 0, 6)
                || !ENCODED_HASH.matcher(hash).matches()) {
            throw new IllegalArgumentException("An encoded password hash is required.");
        }
        return hash;
    }

    /**
     * Adds a role after the caller has authorized the grant.
     */
    public void grantRole(Role role) {
        GlobalRole name = Objects.requireNonNull(role, "A seeded role is required.").getName();
        if (roleAssignments.stream().noneMatch(assignment -> assignment.roleName() == name)) {
            roleAssignments.add(new UserRole(this, role));
        }
    }

    public Set<GlobalRole> getRoles() {
        return roleAssignments.stream().map(UserRole::roleName).collect(Collectors.toUnmodifiableSet());
    }

    public void replaceRoles(Collection<Role> roles) {
        Set<GlobalRole> assigned = roles.stream().map(Role::getName).collect(Collectors.toUnmodifiableSet());
        if (!assigned.contains(GlobalRole.USER)) {
            throw new IllegalArgumentException("The USER role is mandatory.");
        }
        roleAssignments.removeIf(role -> !assigned.contains(role.roleName()));
        roles.forEach(this::grantRole);
    }

    public UserStatus effectiveStatus(Instant now) {
        return status == UserStatus.SUSPENDED && suspendedUntil != null && !now.isBefore(suspendedUntil)
                ? UserStatus.ACTIVE : status;
    }

    public void setRestrictionStatus(UserStatus next, Instant endsAt) {
        if ((next != UserStatus.ACTIVE && next != UserStatus.BANNED && next != UserStatus.SUSPENDED)
                || (next == UserStatus.SUSPENDED) != (endsAt != null)
                || status == UserStatus.PENDING_VERIFICATION || status == UserStatus.DEACTIVATED) {
            throw new IllegalArgumentException("Invalid restriction status.");
        }
        status = next;
        suspendedUntil = endsAt;
    }

    public void deactivate(Instant now) {
        if (effectiveStatus(now) != UserStatus.ACTIVE) {
            throw new IllegalStateException("Only an active account can be deactivated.");
        }
        status = UserStatus.DEACTIVATED;
        suspendedUntil = null;
    }

    public UUID getId() {
        return id;
    }

    public String getEmail() {
        return email;
    }

    public String getUsername() {
        return username;
    }

    public UserStatus getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
