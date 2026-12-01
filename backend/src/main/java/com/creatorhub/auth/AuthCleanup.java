package com.creatorhub.auth;

import java.time.Instant;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class AuthCleanup {

    private final ActionTokens tokens;
    private final SessionRepository sessions;

    AuthCleanup(ActionTokens tokens, SessionRepository sessions) {
        this.tokens = tokens;
        this.sessions = sessions;
    }

    @Scheduled(fixedDelayString = "${creatorhub.auth.cleanup-delay:PT1H}", initialDelayString = "${creatorhub.auth.cleanup-delay:PT1H}")
    @Transactional
    void deleteExpired() {
        Instant now = AuthSessions.now();
        tokens.deleteExpired(now);
        sessions.deleteExpired(now);
    }
}
