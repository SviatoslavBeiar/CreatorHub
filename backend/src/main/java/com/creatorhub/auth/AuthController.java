package com.creatorhub.auth;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.creatorhub.auth.security.AuthSettings;
import com.creatorhub.user.UserAccounts;
import com.creatorhub.user.UserStatus;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.WebUtils;

@RestController
@RequestMapping(AuthController.AUTH_PATH)
class AuthController {

    static final String AUTH_PATH = "/api/v1/auth";
    private static final String REFRESH_COOKIE = "CH-REFRESH";

    private final AccountLifecycle lifecycle;
    private final AuthSessions sessions;
    private final UserAccounts accounts;
    private final AuthRateLimiter rate;
    private final AuthSettings settings;

    AuthController(AccountLifecycle lifecycle, AuthSessions sessions, UserAccounts accounts, AuthRateLimiter rate,
                   AuthSettings settings) {
        this.lifecycle = lifecycle;
        this.sessions = sessions;
        this.accounts = accounts;
        this.rate = rate;
        this.settings = settings;
    }

    @GetMapping("/csrf")
    CsrfResponse csrf(CsrfToken token) {
        return new CsrfResponse(token.getToken());
    }

    @PostMapping("/register")
    ResponseEntity<Void> register(@Valid @RequestBody Registration data, HttpServletRequest request) {
        rate.check("register", request.getRemoteAddr(), data.email());
        try {
            lifecycle.register(data.email(), data.username(), data.displayName(), data.password(), data.passwordConfirmation());
        } catch (DataIntegrityViolationException exception) {
            String message = exception.getMostSpecificCause().getMessage();
            if (message != null && message.contains("\"ux_users_username_lower\"")) {
                throw AuthProblems.username();
            }
            if (message == null || !message.contains("\"ux_users_email_lower\"")) {
                throw exception;
            }
        }
        return ResponseEntity.accepted().build();
    }

    @PostMapping("/verify-email")
    ResponseEntity<Void> verify(@Valid @RequestBody TokenInput data, HttpServletRequest request) {
        rate.check("verify", request.getRemoteAddr(), data.token());
        lifecycle.verify(data.token());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/resend-verification")
    ResponseEntity<Void> resend(@Valid @RequestBody EmailInput data, HttpServletRequest request) {
        rate.check("resend", request.getRemoteAddr(), data.email());
        lifecycle.resend(data.email());
        return ResponseEntity.accepted().build();
    }

    @PostMapping("/login")
    ResponseEntity<AuthResponses.Access> login(@Valid @RequestBody Login data, HttpServletRequest request) {
        rate.check("login", request.getRemoteAddr(), data.email());
        return accessResponse(sessions.login(data.email(), data.password(), request.getHeader(HttpHeaders.USER_AGENT)));
    }

    @PostMapping("/refresh")
    ResponseEntity<AuthResponses.Access> refresh(HttpServletRequest request) {
        String cookie = refreshCookie(request);
        rate.check("refresh", request.getRemoteAddr(), AuthTokens.validFormat(cookie) ? cookie : null);
        AuthSessions.Rotation rotation = sessions.refresh(cookie);
        if (rotation.concurrent()) {
            throw AuthProblems.concurrentRefresh();
        }
        if (rotation.grant() == null) {
            throw AuthProblems.session();
        }
        return accessResponse(rotation.grant());
    }

    @PostMapping("/logout")
    ResponseEntity<Void> logout(HttpServletRequest request) {
        sessions.logout(refreshCookie(request));
        return clearCookie();
    }

    @PostMapping("/logout-all")
    ResponseEntity<Void> logoutAll(@AuthenticationPrincipal Jwt jwt) {
        sessions.logoutAll(subject(jwt), sessionId(jwt));
        return clearCookie();
    }

    @GetMapping("/me")
    AuthResponses.User me(@AuthenticationPrincipal Jwt jwt) {
        return accounts.findById(subject(jwt)).filter(account -> account.status() == UserStatus.ACTIVE)
                .map(AuthResponses.User::from).orElseThrow(AuthProblems::session);
    }

    @GetMapping("/sessions")
    List<AuthResponses.Session> sessions(@AuthenticationPrincipal Jwt jwt) {
        return sessions.list(subject(jwt), sessionId(jwt));
    }

    @DeleteMapping("/sessions/{sessionId}")
    ResponseEntity<Void> revoke(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID sessionId) {
        UUID current = sessionId(jwt);
        sessions.revoke(subject(jwt), current, sessionId);
        return sessionId.equals(current) ? clearCookie() : ResponseEntity.noContent().build();
    }

    @PostMapping("/forgot-password")
    ResponseEntity<Void> forgot(@Valid @RequestBody EmailInput data, HttpServletRequest request) {
        rate.check("forgot", request.getRemoteAddr(), data.email());
        lifecycle.forgot(data.email());
        return ResponseEntity.accepted().build();
    }

    @PostMapping("/reset-password")
    ResponseEntity<Void> reset(@Valid @RequestBody PasswordReset data, HttpServletRequest request) {
        rate.check("reset", request.getRemoteAddr(), data.token());
        lifecycle.reset(data.token(), data.password(), data.passwordConfirmation());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/change-password")
    ResponseEntity<Void> change(@Valid @RequestBody PasswordChange data, @AuthenticationPrincipal Jwt jwt,
                                 HttpServletRequest request) {
        rate.check("change", request.getRemoteAddr(), jwt.getSubject());
        lifecycle.changePassword(subject(jwt), sessionId(jwt), data.currentPassword(), data.password(), data.passwordConfirmation());
        return clearCookie();
    }

    private ResponseEntity<AuthResponses.Access> accessResponse(AuthSessions.Grant grant) {
        Duration remaining = Duration.between(Instant.now(), grant.refreshExpiresAt());
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, cookie(grant.refreshToken(), remaining))
                .body(grant.access());
    }

    private ResponseEntity<Void> clearCookie() {
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO)).build();
    }

    private String cookie(String value, Duration maxAge) {
        return ResponseCookie.from(REFRESH_COOKIE, value).httpOnly(true).secure(settings.secureCookies())
                .sameSite("Lax").path(AUTH_PATH).maxAge(maxAge.isNegative() ? Duration.ZERO : maxAge).build().toString();
    }

    private static String refreshCookie(HttpServletRequest request) {
        var cookie = WebUtils.getCookie(request, REFRESH_COOKIE);
        return cookie == null ? null : cookie.getValue();
    }

    private static UUID subject(Jwt jwt) {
        return UUID.fromString(jwt.getSubject());
    }

    private static UUID sessionId(Jwt jwt) {
        return UUID.fromString(jwt.getClaimAsString("sid"));
    }

    record CsrfResponse(String token) {
        @Override public String toString() { return "CsrfResponse[redacted]"; }
    }

    record EmailInput(@NotBlank @Email @Size(max = 254) String email) {
        EmailInput {
            email = AuthInput.email(email);
        }
        @Override public String toString() { return "EmailInput[redacted]"; }
    }

    record Registration(@NotBlank @Email @Size(max = 254) String email,
                        @NotNull @Pattern(regexp = "[a-z0-9_]{3,32}") String username,
                        @NotBlank @Size(max = 100) String displayName,
                        @NotNull @Size(max = 256) String password,
                        @NotNull @Size(max = 256) String passwordConfirmation) {
        Registration {
            email = AuthInput.email(email);
            username = AuthInput.username(username);
            displayName = displayName == null ? null : displayName.replaceAll("^\\p{IsWhite_Space}+|\\p{IsWhite_Space}+$", "");
        }
        @Override public String toString() { return "Registration[redacted]"; }
    }

    record Login(@NotBlank @Email @Size(max = 254) String email,
                @NotNull @Size(min = 1, max = 256) String password) {
        Login {
            email = AuthInput.email(email);
        }
        @Override public String toString() { return "Login[redacted]"; }
    }

    record TokenInput(@NotBlank @Size(max = 128) String token) {
        @Override public String toString() { return "TokenInput[redacted]"; }
    }

    record PasswordReset(@NotBlank @Size(max = 128) String token,
                         @NotNull @Size(max = 256) String password,
                         @NotNull @Size(max = 256) String passwordConfirmation) {
        @Override public String toString() { return "PasswordReset[redacted]"; }
    }

    record PasswordChange(@NotNull @Size(min = 1, max = 256) String currentPassword,
                          @NotNull @Size(max = 256) String password,
                          @NotNull @Size(max = 256) String passwordConfirmation) {
        @Override public String toString() { return "PasswordChange[redacted]"; }
    }
}
