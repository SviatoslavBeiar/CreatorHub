package com.creatorhub.auth;

import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class AccountDeactivationController {
    private final AccountDeactivation accounts;
    private final AuthRateLimiter rate;
    private final RefreshCookies cookies;

    AccountDeactivationController(AccountDeactivation accounts, AuthRateLimiter rate, RefreshCookies cookies) {
        this.accounts = accounts;
        this.rate = rate;
        this.cookies = cookies;
    }

    @PostMapping("/api/v1/users/me/deactivate")
    ResponseEntity<Void> deactivate(@Valid @RequestBody Confirmation data, @AuthenticationPrincipal Jwt jwt,
                                    HttpServletRequest request) {
        rate.check("deactivate", request.getRemoteAddr(), jwt.getSubject());
        accounts.deactivate(UUID.fromString(jwt.getSubject()), UUID.fromString(jwt.getClaimAsString("sid")),
                data.currentPassword());
        return cookies.clear();
    }

    record Confirmation(@NotNull @Size(min = 1, max = 256) String currentPassword, @AssertTrue boolean confirmed) {
        @Override public String toString() { return "Confirmation[redacted]"; }
    }
}
