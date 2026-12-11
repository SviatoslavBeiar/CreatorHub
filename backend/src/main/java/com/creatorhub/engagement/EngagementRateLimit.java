package com.creatorhub.engagement;

import com.creatorhub.shared.exception.ApiProblem;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Component
final class EngagementRateLimit {
    enum Action { WRITE_COMMENT, REACT, BOOKMARK, MODERATE }
    private record Key(UUID viewer, Action action) {}

    private final Map<Key, Integer> requests = new HashMap<>();
    private final Map<Action, Integer> limits;
    private final Clock clock;
    private final int capacity;
    private long window = -1;

    EngagementRateLimit(Clock clock,
                        @Value("${creatorhub.engagement.rate.comments-per-minute:20}") int comments,
                        @Value("${creatorhub.engagement.rate.reactions-per-minute:90}") int reactions,
                        @Value("${creatorhub.engagement.rate.bookmarks-per-minute:60}") int bookmarks,
                        @Value("${creatorhub.engagement.rate.moderation-per-minute:60}") int moderation,
                        @Value("${creatorhub.engagement.rate.capacity:12000}") int capacity) {
        this.clock = clock;
        this.limits = Map.of(Action.WRITE_COMMENT, comments, Action.REACT, reactions,
                Action.BOOKMARK, bookmarks, Action.MODERATE, moderation);
        this.capacity = capacity;
        if (capacity < 1 || limits.values().stream().anyMatch(limit -> limit < 1)) {
            throw new IllegalArgumentException("Invalid engagement rate limits.");
        }
    }

    synchronized void check(UUID viewer, Action action) {
        long seconds = clock.instant().getEpochSecond();
        if (window != seconds / 60) {
            requests.clear();
            window = seconds / 60;
        }
        var key = new Key(viewer, action);
        if (requests.getOrDefault(key, 0) >= limits.get(action)
                || requests.size() >= capacity && !requests.containsKey(key)) {
            throw new ApiProblem(HttpStatus.TOO_MANY_REQUESTS, "engagement_rate_limited",
                    "Too many engagement requests. Try again shortly.", Duration.ofSeconds(60 - seconds % 60));
        }
        requests.merge(key, 1, Integer::sum);
    }
}
