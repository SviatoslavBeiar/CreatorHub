package com.creatorhub.engagement;

import com.creatorhub.engagement.EngagementRateLimit.Action;
import com.creatorhub.shared.exception.ApiProblem;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EngagementRateLimitTest {
    @Test
    void boundsActorAndActionCountersAndReportsTheCurrentWindowRemainder() {
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(Instant.ofEpochSecond(50));
        var limiter = new EngagementRateLimit(clock, 1, 2, 1, 1, 3);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        limiter.check(first, Action.WRITE_COMMENT);
        rateLimited(limiter, first, Action.WRITE_COMMENT);
        limiter.check(first, Action.REACT);
        limiter.check(second, Action.WRITE_COMMENT);
        rateLimited(limiter, second, Action.BOOKMARK);
        limiter.check(first, Action.REACT);
        rateLimited(limiter, first, Action.REACT);

        when(clock.instant()).thenReturn(Instant.ofEpochSecond(60));
        limiter.check(first, Action.WRITE_COMMENT);
        limiter.check(second, Action.BOOKMARK);
    }

    private static void rateLimited(EngagementRateLimit limiter, UUID viewer, Action action) {
        assertThatThrownBy(() -> limiter.check(viewer, action)).isInstanceOfSatisfying(ApiProblem.class, problem -> {
            assertThat(problem.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
            assertThat(problem.code()).isEqualTo("engagement_rate_limited");
            assertThat(problem.retryAfter()).isEqualTo(Duration.ofSeconds(10));
        });
    }
}
