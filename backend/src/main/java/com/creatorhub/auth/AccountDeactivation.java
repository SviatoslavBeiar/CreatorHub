package com.creatorhub.auth;

import java.util.Map;
import java.util.UUID;

import com.creatorhub.shared.audit.AccountAuditWriter;
import com.creatorhub.shared.exception.ApiProblem;
import com.creatorhub.user.AccountAuthorityLock;
import com.creatorhub.user.GlobalRole;
import com.creatorhub.user.UserAccounts;
import com.creatorhub.user.UserStatus;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class AccountDeactivation {
    private final AccountAuthorityLock authorityLock;
    private final UserAccounts accounts;
    private final AuthSessions sessions;
    private final ActionTokens tokens;
    private final PasswordEncoder passwords;
    private final AccountAuditWriter audit;

    AccountDeactivation(AccountAuthorityLock authorityLock, UserAccounts accounts, AuthSessions sessions,
                        ActionTokens tokens, PasswordEncoder passwords, AccountAuditWriter audit) {
        this.authorityLock = authorityLock;
        this.accounts = accounts;
        this.sessions = sessions;
        this.tokens = tokens;
        this.passwords = passwords;
        this.audit = audit;
    }

    @Transactional
    void deactivate(UUID userId, UUID sessionId, String password) {
        authorityLock.acquire();
        var account = accounts.lock(userId).filter(found -> found.status() == UserStatus.ACTIVE)
                .orElseThrow(AuthProblems::session);
        if (!sessions.active(userId, sessionId)) {
            throw AuthProblems.session();
        }
        if (!passwords.matches(password, account.passwordHash())) {
            throw AuthProblems.currentPassword();
        }
        var now = AuthSessions.now();
        if (account.roles().contains(GlobalRole.ADMIN) && accounts.usableAdminCount(now) <= 1) {
            throw new ApiProblem(HttpStatus.CONFLICT, "last_administrator", "At least one usable administrator must remain.");
        }
        accounts.deactivate(userId, now);
        tokens.invalidate(ActionTokens.Purpose.PASSWORD_RESET, userId, now);
        long revoked = sessions.revokeForAccount(userId, now);
        audit.append(userId, "USER_DEACTIVATED", userId, now,
                Map.of("previousStatus", "ACTIVE", "newStatus", "DEACTIVATED", "revokedSessions", revoked));
    }
}
