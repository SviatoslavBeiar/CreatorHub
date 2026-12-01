package com.creatorhub.auth;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import com.creatorhub.shared.exception.ApiProblem;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
class AuthRateLimiter {

    private static final long WINDOW_SECONDS = 60;
    private final Map<String, Integer> requests = new HashMap<>();
    private final int clientLimit;
    private final int identityLimit;
    private final int capacity;
    private long window = -1;

    AuthRateLimiter(@Value("${creatorhub.auth.rate.client-per-minute:120}") int clientLimit,
                    @Value("${creatorhub.auth.rate.identity-per-minute:10}") int identityLimit,
                    @Value("${creatorhub.auth.rate.capacity:12000}") int capacity) {
        if (identityLimit < 1 || clientLimit < identityLimit || capacity < 2) {
            throw new IllegalArgumentException("Invalid authentication rate limits");
        }
        this.clientLimit = clientLimit;
        this.identityLimit = identityLimit;
        this.capacity = capacity;
    }

    synchronized void check(String operation, String remoteAddress, String normalizedIdentity) {
        long seconds = Instant.now().getEpochSecond();
        long currentWindow = seconds / WINDOW_SECONDS;
        if (window != currentWindow) {
            requests.clear();
            window = currentWindow;
        }

        String clientKey = operation + ":client:" + remoteAddress;
        String identityKey = normalizedIdentity == null ? null : operation + ":identity:" + AuthTokens.digest(normalizedIdentity);
        long newKeys = (requests.containsKey(clientKey) ? 0 : 1)
                + (identityKey == null || requests.containsKey(identityKey) ? 0 : 1);
        if (requests.size() + newKeys > capacity
                || requests.getOrDefault(clientKey, 0) >= clientLimit
                || (identityKey != null && requests.getOrDefault(identityKey, 0) >= identityLimit)) {
            throw new ApiProblem(HttpStatus.TOO_MANY_REQUESTS, "rate_limited", "Too many requests. Try again shortly.",
                    Duration.ofSeconds(WINDOW_SECONDS - seconds % WINDOW_SECONDS));
        }
        requests.merge(clientKey, 1, Integer::sum);
        if (identityKey != null) {
            requests.merge(identityKey, 1, Integer::sum);
        }
    }
}
