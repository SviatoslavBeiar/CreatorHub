package com.creatorhub.creator;

import java.util.UUID;

import com.creatorhub.auth.AuthSessions;
import com.creatorhub.user.GlobalRole;
import com.creatorhub.user.UserAccounts;
import com.creatorhub.user.UserAccounts.Account;
import com.creatorhub.user.UserStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

@Component
class CreatorAccess {

    private final UserAccounts accounts;
    private final AuthSessions sessions;

    CreatorAccess(UserAccounts accounts, AuthSessions sessions) {
        this.accounts = accounts;
        this.sessions = sessions;
    }

    Account lockActive(Jwt jwt) {
        UUID userId = userId(jwt);
        Account account = accounts.lock(userId).filter(user -> user.status() == UserStatus.ACTIVE)
                .orElseThrow(CreatorProblems::invalidSession);
        if (!sessions.active(userId, UUID.fromString(jwt.getClaimAsString("sid")))) {
            throw CreatorProblems.invalidSession();
        }
        return account;
    }

    UUID lockOwner(Jwt jwt) {
        Account account = lockActive(jwt);
        if (!account.roles().contains(GlobalRole.CREATOR)) {
            throw new AccessDeniedException("The account lacks the required creator role.");
        }
        return account.id();
    }

    static UUID userId(Jwt jwt) {
        return UUID.fromString(jwt.getSubject());
    }
}
