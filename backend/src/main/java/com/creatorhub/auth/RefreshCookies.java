package com.creatorhub.auth;

import java.time.Duration;

import com.creatorhub.auth.security.AuthSettings;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

@Component
class RefreshCookies {

    static final String NAME = "CH-REFRESH";

    private final AuthSettings settings;

    RefreshCookies(AuthSettings settings) {
        this.settings = settings;
    }

    String issue(String value, Duration maxAge) {
        return ResponseCookie.from(NAME, value).httpOnly(true).secure(settings.secureCookies())
                .sameSite("Lax").path(AuthController.AUTH_PATH)
                .maxAge(maxAge.isNegative() ? Duration.ZERO : maxAge).build().toString();
    }

    ResponseEntity<Void> clear() {
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, issue("", Duration.ZERO)).build();
    }
}
