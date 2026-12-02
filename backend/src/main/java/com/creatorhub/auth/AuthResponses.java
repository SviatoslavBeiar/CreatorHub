package com.creatorhub.auth;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import com.creatorhub.user.GlobalRole;
import com.creatorhub.user.UserAccounts.Account;
import com.creatorhub.user.UserStatus;

final class AuthResponses {

    private AuthResponses() {}

    record User(UUID id, String email, String username, String displayName, Set<GlobalRole> roles,
                UserStatus accountStatus, boolean emailVerified, Instant createdAt, String avatarUrl) {

        @Override public String toString() { return "User[redacted]"; }

        static User from(Account account) {
            return new User(account.id(), account.email(), account.username(), account.displayName(),
                    account.roles(), account.status(), account.status() == UserStatus.ACTIVE, account.createdAt(),
                    account.avatarUrl());
        }
    }

    record Access(String accessToken, long expiresIn, User user) {
        @Override public String toString() { return "Access[redacted]"; }
    }

    record Session(UUID id, boolean current, Instant createdAt, Instant expiresAt, Instant lastActivityAt,
                   String device) {}
}
