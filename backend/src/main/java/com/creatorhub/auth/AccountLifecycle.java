package com.creatorhub.auth;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import com.creatorhub.auth.ActionTokens.ActionToken;
import com.creatorhub.auth.ActionTokens.Purpose;
import com.creatorhub.auth.mail.AuthMail;
import com.creatorhub.auth.security.AuthSettings;
import com.creatorhub.user.UserAccounts;
import com.creatorhub.user.UserAccounts.Account;
import com.creatorhub.user.UserStatus;
import com.creatorhub.user.UsernamePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class AccountLifecycle {

    private static final Logger LOG = LoggerFactory.getLogger(AccountLifecycle.class);

    private final UserAccounts accounts;
    private final ActionTokens tokens;
    private final PasswordEncoder passwords;
    private final AuthSessions sessions;
    private final AuthMail mail;
    private final AuthSettings settings;

    AccountLifecycle(UserAccounts accounts, ActionTokens tokens, PasswordEncoder passwords,
                     AuthSessions sessions, AuthMail mail, AuthSettings settings) {
        this.accounts = accounts;
        this.tokens = tokens;
        this.passwords = passwords;
        this.sessions = sessions;
        this.mail = mail;
        this.settings = settings;
    }

    @Transactional
    void register(String email, String username, String displayName, String password, String confirmation) {
        AuthInput.validateNewPassword(password, confirmation);
        if (!UsernamePolicy.isAssignable(username) || accounts.usernameTaken(username)) {
            throw AuthProblems.username();
        }
        Account account = accounts.create(email, username, displayName, passwords.encode(password));
        sendVerification(account, AuthSessions.now());
    }

    @Transactional
    void resend(String email) {
        lockedByEmail(email, UserStatus.PENDING_VERIFICATION).ifPresent(account -> sendVerification(account, AuthSessions.now()));
    }

    @Transactional
    void verify(String rawToken) {
        String digest = validDigest(rawToken);
        Account account = lockTokenOwner(Purpose.VERIFICATION, digest, UserStatus.PENDING_VERIFICATION);
        use(Purpose.VERIFICATION, digest, AuthSessions.now());
        accounts.activate(account.id());
        LOG.atInfo().log("Authentication email verified");
    }

    @Transactional
    void forgot(String email) {
        lockedByEmail(email, UserStatus.ACTIVE).ifPresent(account -> {
            String token = tokens.issue(Purpose.PASSWORD_RESET, account.id(), AuthSessions.now(), settings.resetTtl());
            mail.reset(account.email(), token);
        });
    }

    @Transactional
    void reset(String rawToken, String password, String confirmation) {
        AuthInput.validateNewPassword(password, confirmation);
        String digest = validDigest(rawToken);
        Account account = lockTokenOwner(Purpose.PASSWORD_RESET, digest, UserStatus.ACTIVE);
        String hash = passwords.encode(password);
        Instant now = AuthSessions.now();
        use(Purpose.PASSWORD_RESET, digest, now);
        updateCredential(account, hash, now);
        LOG.atInfo().log("Authentication password reset");
    }

    @Transactional
    void changePassword(UUID userId, UUID sessionId, String current, String password, String confirmation) {
        AuthInput.validateNewPassword(password, confirmation);
        Account account = accounts.lock(userId).filter(found -> found.status() == UserStatus.ACTIVE)
                .orElseThrow(AuthProblems::session);
        if (!sessions.active(userId, sessionId)) {
            throw AuthProblems.session();
        }
        if (!passwords.matches(current, account.passwordHash())) {
            throw AuthProblems.currentPassword();
        }
        String hash = passwords.encode(password);
        updateCredential(account, hash, AuthSessions.now());
        LOG.atInfo().log("Authentication password changed");
    }

    private Optional<Account> lockedByEmail(String email, UserStatus status) {
        return accounts.findByEmail(email).flatMap(found -> accounts.lock(found.id()))
                .filter(account -> account.status() == status && email.equals(AuthInput.email(account.email())));
    }

    private void updateCredential(Account account, String hash, Instant now) {
        accounts.changePassword(account.id(), hash);
        tokens.invalidate(Purpose.PASSWORD_RESET, account.id(), now);
        sessions.revokeAllLocked(account.id(), now);
        mail.passwordChanged(account.email());
    }

    private void sendVerification(Account account, Instant now) {
        String token = tokens.issue(Purpose.VERIFICATION, account.id(), now, settings.verificationTtl());
        mail.verification(account.email(), token);
    }

    private static String validDigest(String token) {
        if (!AuthTokens.validFormat(token)) {
            throw AuthProblems.token();
        }
        return AuthTokens.digest(token);
    }

    private Account lockTokenOwner(Purpose purpose, String digest, UserStatus required) {
        ActionToken token = tokens.find(purpose, digest).orElseThrow(AuthProblems::token);
        return accounts.lock(token.userId()).filter(account -> account.status() == required)
                .orElseThrow(AuthProblems::token);
    }

    private void use(Purpose purpose, String digest, Instant now) {
        ActionToken token = tokens.find(purpose, digest).orElseThrow(AuthProblems::token);
        if (token.used()) {
            throw AuthProblems.token();
        }
        if (!now.isBefore(token.expiresAt())) {
            throw AuthProblems.expiredToken();
        }
        if (!tokens.consume(purpose, token.id(), now)) {
            throw AuthProblems.token();
        }
    }
}
