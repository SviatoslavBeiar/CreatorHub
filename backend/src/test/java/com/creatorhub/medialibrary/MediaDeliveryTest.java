package com.creatorhub.medialibrary;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import com.creatorhub.auth.security.AuthSettings;
import com.creatorhub.media.MediaStorage;
import com.creatorhub.shared.exception.ApiProblem;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MediaDeliveryTest {
    @Test
    void signsAnExactPathAndLiveSessionIdentityAndRejectsExpiryOrReplay() {
        Clock clock = mock(Clock.class);
        Instant now = Instant.parse("2026-01-05T12:00:00Z");
        when(clock.instant()).thenReturn(now);
        AuthSettings auth = mock(AuthSettings.class);
        when(auth.secureCookies()).thenReturn(true);
        LibrarySettings settings = new LibrarySettings(2048, 1024, 1024, 1024, 1024,
                Duration.ofSeconds(30), Duration.ofMinutes(10));
        MediaDelivery delivery = new MediaDelivery(mock(MediaStorage.class), clock, auth, settings);
        UUID user = UUID.randomUUID();
        UUID session = UUID.randomUUID();
        String path = "/api/v1/creators/me/media/" + UUID.randomUUID() + "/content";
        var response = new MockHttpServletResponse();
        var grant = delivery.issue(path, user, session, response);
        assertThat(grant.url()).isEqualTo(path);
        assertThat(grant.expiresAt()).isEqualTo(now.plusSeconds(30));
        String setCookie = response.getHeader("Set-Cookie");
        assertThat(setCookie).contains("HttpOnly", "Secure", "SameSite=Strict", "Path=" + path, "Max-Age=30");
        assertThat(response.getHeader("Cache-Control")).isEqualTo("private, no-store");
        String cookieValue = setCookie.substring("CH-MEDIA=".length(), setCookie.indexOf(';'));
        var cookie = new Cookie("CH-MEDIA", cookieValue);
        assertThat(delivery.identity(path, request(path, cookie))).isEqualTo(new MediaDelivery.Identity(user, session));

        String other = "/api/v1/creators/me/media/" + UUID.randomUUID() + "/content";
        assertThatThrownBy(() -> delivery.identity(other, request(other, cookie))).isInstanceOf(ApiProblem.class);
        when(clock.instant()).thenReturn(now.plusSeconds(30));
        assertThatThrownBy(() -> delivery.identity(path, request(path, cookie))).isInstanceOf(ApiProblem.class);
    }

    private static MockHttpServletRequest request(String path, Cookie cookie) {
        var request = new MockHttpServletRequest("GET", path);
        request.setCookies(cookie);
        return request;
    }
}
