package com.creatorhub.auth;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import com.creatorhub.auth.security.AccessTokens;
import com.creatorhub.auth.security.AuthSettings;
import com.creatorhub.user.UserAccounts;
import com.creatorhub.user.UserAccounts.Account;
import com.creatorhub.user.UserStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthSessions {

    private static final Logger LOG = LoggerFactory.getLogger(AuthSessions.class);

    private final SessionRepository sessions;
    private final UserAccounts accounts;
    private final AuthenticationManager authentication;
    private final AccessTokens accessTokens;
    private final AuthSettings settings;

    AuthSessions(SessionRepository sessions, UserAccounts accounts, AuthenticationManager authentication,
                 AccessTokens accessTokens, AuthSettings settings) {
        this.sessions = sessions;
        this.accounts = accounts;
        this.authentication = authentication;
        this.accessTokens = accessTokens;
        this.settings = settings;
    }

    @Transactional
    Grant login(String email, String password, String userAgent) {
        Account verified;
        try {
            verified = (Account) authentication.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(email, password))
                    .getPrincipal();
        } catch (AuthenticationException exception) {
            LOG.atInfo().log("Authentication login failed");
            throw AuthProblems.credentials();
        }

        Account account = accounts.lock(verified.id()).orElseThrow(AuthProblems::credentials);
        if (account.status() != UserStatus.ACTIVE || !verified.passwordHash().equals(account.passwordHash())) {
            LOG.atInfo().log("Authentication login failed");
            throw AuthProblems.credentials();
        }
        Instant now = now();
        UUID sessionId = UUID.randomUUID();
        Instant expires = now.plus(settings.refreshTtl());
        String refreshToken = AuthTokens.generate();
        sessions.create(sessionId, account.id(), now, expires, describeDevice(userAgent));
        sessions.issue(UUID.randomUUID(), account.id(), sessionId, refreshToken, now, expires);
        LOG.atInfo().log("Authentication login succeeded");
        return grant(account, sessionId, refreshToken, now, expires);
    }

    @Transactional
    Rotation refresh(String rawToken) {
        if (!AuthTokens.validFormat(rawToken)) {
            return Rotation.invalid();
        }
        String digest = AuthTokens.digest(rawToken);
        SessionRepository.RefreshRecord presented = sessions.findToken(digest).orElse(null);
        if (presented == null) {
            return Rotation.invalid();
        }
        Account account = accounts.lock(presented.userId()).orElse(null);
        if (account == null || account.status() != UserStatus.ACTIVE) {
            return Rotation.invalid();
        }

        Instant now = now();
        SessionRepository.RefreshRecord token = sessions.findToken(digest).orElse(null);
        if (token == null || !token.available(now)) {
            return Rotation.invalid();
        }
        if (token.consumedAt() != null) {
            if (now.isBefore(token.consumedAt().plus(settings.replayGrace()))) {
                return Rotation.conflict();
            }
            sessions.revoke(account.id(), token.sessionId(), now);
            LOG.atWarn().log("Authentication refresh replay revoked a session");
            return Rotation.invalid();
        }

        String replacement = AuthTokens.generate();
        sessions.replace(token, UUID.randomUUID(), replacement, now);
        return Rotation.success(grant(account, token.sessionId(), replacement, now, token.sessionExpiresAt()));
    }

    public boolean active(UUID userId, UUID sessionId) {
        return sessions.active(userId, sessionId, now());
    }

    @Transactional
    void logout(String rawToken) {
        if (!AuthTokens.validFormat(rawToken)) {
            return;
        }
        sessions.findToken(AuthTokens.digest(rawToken)).ifPresent(token -> {
            if (accounts.lock(token.userId()).isPresent() && sessions.revoke(token.userId(), token.sessionId(), now())) {
                LOG.atInfo().log("Authentication session logged out");
            }
        });
    }

    @Transactional
    void logoutAll(UUID userId, UUID current) {
        Instant now = lockActiveSession(userId, current);
        revokeAllLocked(userId, now);
        LOG.atInfo().log("Authentication sessions revoked");
    }

    @Transactional
    void revoke(UUID userId, UUID current, UUID sessionId) {
        Instant now = lockActiveSession(userId, current);
        if (!sessions.revoke(userId, sessionId, now)) {
            throw AuthProblems.sessionNotFound();
        }
        LOG.atInfo().log("Authentication session revoked");
    }

    private Instant lockActiveSession(UUID userId, UUID current) {
        accounts.lock(userId).filter(account -> account.status() == UserStatus.ACTIVE)
                .orElseThrow(AuthProblems::session);
        Instant now = now();
        if (!sessions.active(userId, current, now)) {
            throw AuthProblems.session();
        }
        return now;
    }

    void revokeAllLocked(UUID userId, Instant now) {
        sessions.revokeAll(userId, now);
    }

    /** Revokes live sessions atomically with an administrative action under the owning account lock. */
    @Transactional(propagation = Propagation.MANDATORY)
    public long revokeForAccount(UUID userId, Instant now) {
        return sessions.revokeAll(userId, now);
    }

    List<AuthResponses.Session> list(UUID userId, UUID current) {
        return sessions.list(userId, current, now());
    }

    private Grant grant(Account account, UUID sessionId, String refreshToken, Instant now, Instant refreshExpiresAt) {
        String jwt = accessTokens.issue(account.id(), sessionId, account.roles(), now);
        AuthResponses.Access access = new AuthResponses.Access(jwt, settings.accessTtl().toSeconds(), AuthResponses.User.from(account));
        return new Grant(access, refreshToken, refreshExpiresAt);
    }

    private static String describeDevice(String userAgent) {
        if (userAgent == null) {
            return null;
        }
        String ua = userAgent.toLowerCase(Locale.ROOT);
        if (ua.contains("edg/")) return "Microsoft Edge";
        if (ua.contains("firefox/") || ua.contains("fxios/")) return "Firefox";
        if (ua.contains("chrome/") || ua.contains("crios/")) return "Chrome";
        if (ua.contains("safari/")) return "Safari";
        return null;
    }

    static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    record Grant(AuthResponses.Access access, String refreshToken, Instant refreshExpiresAt) {
        @Override public String toString() { return "Grant[redacted]"; }
    }

    record Rotation(Grant grant, boolean concurrent) {

        static Rotation success(Grant grant) { return new Rotation(grant, false); }

        static Rotation invalid() { return new Rotation(null, false); }

        static Rotation conflict() { return new Rotation(null, true); }
    }
}
