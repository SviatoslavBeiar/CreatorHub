package com.creatorhub.user.entity;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

@Entity
@Table(name = "user_profiles")
@EntityListeners(AuditingEntityListener.class)
public class UserProfile {

    private static final Pattern DISPLAY_NAME =
            Pattern.compile("\\P{IsWhite_Space}(?:.*\\P{IsWhite_Space})?", Pattern.DOTALL);

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, unique = true, updatable = false)
    private UserAccount user;

    @Column(name = "display_name", nullable = false, length = 100)
    private String displayName;

    @Column(length = 1000)
    private String bio;

    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @LastModifiedDate
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected UserProfile() {}

    public UserProfile(UserAccount user, String displayName, String bio) {
        this.user = Objects.requireNonNull(user, "A user account is required.");
        if (displayName == null || displayName.codePointCount(0, displayName.length()) > 100
                || !DISPLAY_NAME.matcher(displayName).matches()) {
            throw new IllegalArgumentException("A display name of up to 100 characters without surrounding whitespace is required.");
        }
        if (bio != null && bio.codePointCount(0, bio.length()) > 1_000) {
            throw new IllegalArgumentException("A bio may contain up to 1000 characters.");
        }
        this.displayName = displayName;
        this.bio = bio;
    }

    public UUID getId() {
        return id;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getBio() {
        return bio;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
