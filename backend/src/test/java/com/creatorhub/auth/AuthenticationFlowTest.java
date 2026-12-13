package com.creatorhub.auth;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.creatorhub.auth.mail.AuthMail;
import com.creatorhub.auth.security.AccessIdentity;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN;
import static org.springframework.http.HttpHeaders.ORIGIN;
import static org.springframework.http.HttpHeaders.SET_COOKIE;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "creatorhub.auth.secure-cookies=true",
        "creatorhub.auth.rate.identity-per-minute=6",
        "creatorhub.auth.replay-grace=10s"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Testcontainers
class AuthenticationFlowTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-bookworm");

    private static final String API = "/api/v1/auth";
    private static final String PASSWORD = "a long unique password for tests";
    private static final String REPLACEMENT_PASSWORD = "another long password for tests";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient jdbc;
    @Autowired AuthCleanup cleanup;
    @Autowired AccessIdentity identity;
    @Autowired JwtEncoder encoder;
    @Autowired JwtDecoder decoder;
    @MockitoBean AuthMail mail;

    private final Map<String, String> verification = new ConcurrentHashMap<>();
    private final Map<String, String> recovery = new ConcurrentHashMap<>();

    @BeforeEach
    void captureEmailTokens() {
        doAnswer(call -> { verification.put(call.getArgument(0), call.getArgument(1)); return null; })
                .when(mail).verification(anyString(), anyString());
        doAnswer(call -> { recovery.put(call.getArgument(0), call.getArgument(1)); return null; })
                .when(mail).reset(anyString(), anyString());
    }

    @Test
    void registersPendingProfileWithOnlyUserRoleAndHashThenVerifiesAndSignsIn() throws Exception {
        Browser browser = browser();
        String username = username();
        String email = email(username);
        perform(browser, "/register", registerData(email.toUpperCase(java.util.Locale.ROOT), username, PASSWORD))
                .andExpect(status().isAccepted());
        assertThat(jdbc.sql("select password_hash from users where email = ?").param(email).query(String.class).single())
                .startsWith("{argon2}$argon2id$").doesNotContain(PASSWORD);
        assertThat(jdbc.sql("select status from users where email = ?").param(email).query(String.class).single())
                .isEqualTo("PENDING_VERIFICATION");
        assertThat(jdbc.sql("select token_hash from email_verification_tokens t join users u on t.user_id=u.id where u.email=?")
                .param(email).query(String.class).single()).isEqualTo(AuthTokens.digest(verification.get(email)));
        assertThat(jdbc.sql("select display_name from user_profiles p join users u on p.user_id=u.id where u.email=?")
                .param(email).query(String.class).single()).isEqualTo("Test Creator");

        perform(browser, "/login", credentials(email, PASSWORD)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("invalid_credentials"));
        verify(browser, verification.get(email), 204);
        verify(browser, verification.get(email), 400);
        Grant grant = login(browser, email, PASSWORD);
        mvc.perform(get(API + "/me").header(AUTHORIZATION, "Bearer " + grant.access()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.roles.length()").value(1))
                .andExpect(jsonPath("$.roles[0]").value("USER"))
                .andExpect(jsonPath("$.emailVerified").value(true))
                .andExpect(jsonPath("$.accountStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.passwordHash").doesNotExist());
        assertThat(grant.cookieAttributes()).contains("HttpOnly", "Secure", "SameSite=Lax", "Path=/api/v1/auth")
                .doesNotContain("Domain=");
    }

    @Test
    void enforcesCsrfAndOriginAndRejectsBadRegistrationAndDuplicateUsername() throws Exception {
        Browser browser = browser();
        String username = username();
        String email = email(username);
        mvc.perform(post(API + "/register").contentType("application/json").content(json.writeValueAsString(registerData(email, username, PASSWORD))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("csrf_invalid"));
        mvc.perform(body(browser, "/register", registerData(email, username, PASSWORD)).servletPath(API + "/register")
                        .header(ORIGIN, "https://unrelated.example.test"))
                .andExpect(status().isForbidden());
        perform(browser, "/register", registerData("invalid-email", username, PASSWORD))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("validation_failed"));
        perform(browser, "/register", Map.of("email", email, "username", username, "displayName", "Test Creator",
                        "password", PASSWORD, "passwordConfirmation", REPLACEMENT_PASSWORD))
                .andExpect(status().isBadRequest());
        perform(browser, "/register", registerData(email, username, PASSWORD)).andExpect(status().isAccepted());
        perform(browser, "/register", registerData(email.toUpperCase(java.util.Locale.ROOT), username(), PASSWORD))
                .andExpect(status().isAccepted());
        perform(browser, "/register", registerData(email(username()), username.toUpperCase(java.util.Locale.ROOT), PASSWORD))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("username_unavailable"));
        assertThat(jdbc.sql("select count(*) from users where email=?").param(email).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void registrationRacesPreserveEmailPrivacyAndUsernameUniqueness() throws Exception {
        Browser browser = browser();
        String email = email(username());
        var emails = race(
                () -> perform(browser, "/register", registerData(email, username(), PASSWORD)).andReturn().getResponse().getStatus(),
                () -> perform(browser, "/register", registerData(email, username(), PASSWORD)).andReturn().getResponse().getStatus());
        assertThat(emails).containsExactly(202, 202);
        assertThat(jdbc.sql("select count(*) from users where email=?").param(email).query(Long.class).single()).isEqualTo(1);

        String username = username();
        var usernames = race(
                () -> perform(browser, "/register", registerData(email(username()), username, PASSWORD)).andReturn().getResponse().getStatus(),
                () -> perform(browser, "/register", registerData(email(username()), username, PASSWORD)).andReturn().getResponse().getStatus());
        assertThat(usernames).containsExactlyInAnyOrder(202, 409);
        assertThat(jdbc.sql("select count(*) from users where username=?").param(username).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void resendInvalidatesOldLinkAndSuspendedAccountCannotVerify() throws Exception {
        Browser browser = browser();
        String email = pending(browser);
        String original = verification.get(email);
        perform(browser, "/resend-verification", Map.of("email", email)).andExpect(status().isAccepted());
        String replacement = verification.get(email);
        assertThat(replacement.equals(original)).isFalse();
        verify(browser, original, 400);
        jdbc.sql("update users set status='SUSPENDED' where email=?").param(email).update();
        verify(browser, replacement, 400);
        perform(browser, "/login", credentials(email, PASSWORD)).andExpect(status().isUnauthorized());
    }

    @Test
    void emailVerificationIsSingleUseEvenUnderConcurrentRequests() throws Exception {
        Browser browser = browser();
        String token = verification.get(pending(browser));
        List<Integer> statuses = race(() -> perform(browser, "/verify-email", Map.of("token", token))
                .andReturn().getResponse().getStatus());
        assertThat(statuses).containsExactlyInAnyOrder(204, 400);
    }

    @Test
    void refreshRaceRotatesOnceAndLateReplayRevokesFamilyEvenAfterErrorResponse() throws Exception {
        Browser browser = browser();
        Grant original = login(browser, active(browser), PASSWORD);
        List<MvcResult> results = race(() -> refresh(browser, original.refresh()));
        assertThat(results.stream().map(result -> result.getResponse().getStatus()).toList()).containsExactlyInAnyOrder(200, 409);
        MvcResult success = results.stream().filter(result -> result.getResponse().getStatus() == 200).findFirst().orElseThrow();
        MvcResult conflict = results.stream().filter(result -> result.getResponse().getStatus() == 409).findFirst().orElseThrow();
        assertThat(conflict.getResponse().getHeader(SET_COOKIE)).isNull();
        Grant rotated = grant(success);
        assertThat(rotated.refresh().getValue().equals(original.refresh().getValue())).isFalse();
        assertThat(jdbc.sql("select count(distinct expires_at) from refresh_tokens where family_id = (select family_id from refresh_tokens where token_hash=?)")
                .param(AuthTokens.digest(original.refresh().getValue())).query(Long.class).single()).isEqualTo(1);

        jdbc.sql("""
                update refresh_tokens set created_at=current_timestamp - interval '1 minute',
                    consumed_at=current_timestamp - interval '30 seconds' where token_hash=?
                """).param(AuthTokens.digest(original.refresh().getValue())).update();
        assertThat(refresh(browser, original.refresh()).getResponse().getStatus()).isEqualTo(401);
        assertThat(refresh(browser, rotated.refresh()).getResponse().getStatus()).isEqualTo(401);
        mvc.perform(get(API + "/me").header(AUTHORIZATION, "Bearer " + rotated.access())).andExpect(status().isUnauthorized());
    }

    @Test
    void revocationEnforcesOwnershipAndImmediatelyRejectsOldAccessTokens() throws Exception {
        Browser browser = browser();
        String email = active(browser);
        Grant first = login(browser, email, PASSWORD);
        Grant second = login(browser, email, PASSWORD);
        Grant outsider = login(browser, active(browser), PASSWORD);
        JsonNode list = response(mvc.perform(get(API + "/sessions").header(AUTHORIZATION, "Bearer " + first.access()))
                .andExpect(status().isOk()).andReturn());
        assertThat(list.size()).isEqualTo(2);
        String current = null;
        for (JsonNode session : list) {
            if (session.path("current").asBoolean()) current = session.path("id").asString();
        }
        assertThat(current).isNotBlank();
        mvc.perform(csrf(delete(API + "/sessions/" + current), browser).header(AUTHORIZATION, "Bearer " + outsider.access()))
                .andExpect(status().isNotFound());
        mvc.perform(csrf(delete(API + "/sessions/" + current), browser).header(AUTHORIZATION, "Bearer " + second.access()))
                .andExpect(status().isNoContent());
        mvc.perform(get(API + "/me").header(AUTHORIZATION, "Bearer " + first.access())).andExpect(status().isUnauthorized());
        mvc.perform(csrf(post(API + "/logout-all"), browser).header(AUTHORIZATION, "Bearer " + second.access()))
                .andExpect(status().isNoContent());
        mvc.perform(get(API + "/me").header(AUTHORIZATION, "Bearer " + second.access())).andExpect(status().isUnauthorized());
    }

    @Test
    void resetUsesTokenOnceRevokesSessionsAndSupportsPasswordChange() throws Exception {
        Browser browser = browser();
        String email = active(browser);
        Grant initial = login(browser, email, PASSWORD);
        perform(browser, "/forgot-password", Map.of("email", email(username()))).andExpect(status().isAccepted());
        perform(browser, "/forgot-password", Map.of("email", email)).andExpect(status().isAccepted());
        String token = recovery.get(email);
        Map<String, String> reset = Map.of("token", token, "password", REPLACEMENT_PASSWORD, "passwordConfirmation", REPLACEMENT_PASSWORD);
        assertThat(race(() -> perform(browser, "/reset-password", reset).andReturn().getResponse().getStatus()))
                .containsExactlyInAnyOrder(204, 400);
        mvc.perform(get(API + "/me").header(AUTHORIZATION, "Bearer " + initial.access())).andExpect(status().isUnauthorized());
        Grant next = login(browser, email, REPLACEMENT_PASSWORD);
        mvc.perform(body(browser, "/change-password", changeData("wrong password"))
                        .header(AUTHORIZATION, "Bearer " + next.access())).andExpect(status().isUnauthorized());
        mvc.perform(body(browser, "/change-password", changeData(REPLACEMENT_PASSWORD))
                        .header(AUTHORIZATION, "Bearer " + next.access())).andExpect(status().isNoContent());
        mvc.perform(get(API + "/me").header(AUTHORIZATION, "Bearer " + next.access())).andExpect(status().isUnauthorized());
        login(browser, email, PASSWORD);
    }

    @Test
    void failedResetTransactionRollsBackTokenConsumptionPasswordAndSessionChanges() throws Exception {
        Browser browser = browser();
        String email = active(browser);
        Grant original = login(browser, email, PASSWORD);
        perform(browser, "/forgot-password", Map.of("email", email)).andExpect(status().isAccepted());
        String token = recovery.get(email);
        var reset = Map.of("token", token, "password", REPLACEMENT_PASSWORD, "passwordConfirmation", REPLACEMENT_PASSWORD);

        doThrow(new IllegalStateException("Fixture failure before transaction commit")).when(mail).passwordChanged(email);
        perform(browser, "/reset-password", reset).andExpect(status().isInternalServerError());
        mvc.perform(get(API + "/me").header(AUTHORIZATION, "Bearer " + original.access())).andExpect(status().isOk());
        perform(browser, "/login", credentials(email, REPLACEMENT_PASSWORD)).andExpect(status().isUnauthorized());
        login(browser, email, PASSWORD);

        doNothing().when(mail).passwordChanged(email);
        perform(browser, "/reset-password", reset).andExpect(status().isNoContent());
        assertUnauthorized(original.access());
        login(browser, email, REPLACEMENT_PASSWORD);
    }

    @Test
    void logoutClearsCookieAndRevokesAccessAndRefresh() throws Exception {
        Browser browser = browser();
        Grant grant = login(browser, active(browser), PASSWORD);
        MvcResult logout = mvc.perform(csrf(post(API + "/logout"), browser).cookie(grant.refresh()))
                .andExpect(status().isNoContent()).andReturn();
        assertThat(logout.getResponse().getHeader(SET_COOKIE)).contains("Max-Age=0", "Path=/api/v1/auth", "HttpOnly", "Secure");
        assertThat(refresh(browser, grant.refresh()).getResponse().getStatus()).isEqualTo(401);
        mvc.perform(get(API + "/me").header(AUTHORIZATION, "Bearer " + grant.access())).andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsExpiredVerificationAndResetAndCleansExpiredSessions() throws Exception {
        Browser browser = browser();
        String pending = pending(browser);
        String verificationToken = verification.get(pending);
        jdbc.sql("""
                update email_verification_tokens set created_at=current_timestamp - interval '2 hours',
                    expires_at=current_timestamp - interval '1 hour' where token_hash=?
                """).param(AuthTokens.digest(verificationToken)).update();
        perform(browser, "/verify-email", Map.of("token", verificationToken)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("expired_token"));

        String email = active(browser);
        Grant grant = login(browser, email, PASSWORD);
        perform(browser, "/forgot-password", Map.of("email", email)).andExpect(status().isAccepted());
        String resetToken = recovery.get(email);
        jdbc.sql("""
                update password_reset_tokens set created_at=current_timestamp - interval '2 hours',
                    expires_at=current_timestamp - interval '1 hour' where token_hash=?
                """).param(AuthTokens.digest(resetToken)).update();
        perform(browser, "/reset-password", Map.of("token", resetToken, "password", REPLACEMENT_PASSWORD,
                        "passwordConfirmation", REPLACEMENT_PASSWORD)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("expired_token"));
        jdbc.sql("""
                update auth_sessions set created_at=current_timestamp - interval '2 hours',
                    last_activity_at=current_timestamp - interval '2 hours', expires_at=current_timestamp - interval '1 hour'
                where family_id = (select family_id from refresh_tokens where token_hash = ?)
                """).param(AuthTokens.digest(grant.refresh().getValue())).update();
        assertThat(refresh(browser, grant.refresh()).getResponse().getStatus()).isEqualTo(401);
        cleanup.deleteExpired();
        assertThat(jdbc.sql("select count(*) from refresh_tokens where token_hash=?").param(AuthTokens.digest(grant.refresh().getValue()))
                .query(Long.class).single()).isZero();
    }

    @Test
    void rateLimitsLoginAttemptsWithoutRevealingWhetherTheAccountExists() throws Exception {
        Browser browser = browser();
        String absent = email(username());
        perform(browser, "/login", credentials(absent, PASSWORD)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("invalid_credentials"));
        MvcResult limited = null;
        for (int attempt = 0; attempt < 20 && limited == null; attempt++) {
            MvcResult result = perform(browser, "/login", credentials(absent, PASSWORD)).andReturn();
            if (result.getResponse().getStatus() == 429) limited = result;
        }
        assertThat(limited).isNotNull();
        assertThat(limited.getResponse().getHeader("Retry-After")).isNotBlank();
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUSPENDED", "BANNED", "DEACTIVATED"})
    void nonActiveStatusRejectsLoginAndExistingTokens(String accountStatus) throws Exception {
        Browser browser = browser();
        String email = active(browser);
        Grant grant = login(browser, email, PASSWORD);
        jdbc.sql("update users set status=? where email=?").params(accountStatus, email).update();
        perform(browser, "/login", credentials(email, PASSWORD)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("invalid_credentials"));
        assertThat(refresh(browser, grant.refresh()).getResponse().getStatus()).isEqualTo(401);
        assertUnauthorized(grant.access());
    }

    @Test
    void jwtRequiresSignatureAlgorithmIssuerAudienceAndCurrentSession() throws Exception {
        Browser browser = browser();
        Grant grant = login(browser, active(browser), PASSWORD);
        var parsed = SignedJWT.parse(grant.access());
        var validClaims = parsed.getJWTClaimsSet();
        String keyId = parsed.getHeader().getKeyID();
        Instant now = Instant.now();
        List<String> invalid = new ArrayList<>();
        invalid.add(signFixture(validClaims, keyId, "urn:wrong-issuer", "creatorhub-api", now.minusSeconds(1), now.plusSeconds(60)));
        invalid.add(signFixture(validClaims, keyId, "urn:creatorhub", "wrong-audience", now.minusSeconds(1), now.plusSeconds(60)));
        invalid.add(signFixture(validClaims, keyId, "urn:creatorhub", "creatorhub-api", now.minusSeconds(100), now.minusSeconds(1)));
        String[] parts = grant.access().split("\\.");
        invalid.add(parts[0] + "." + parts[1] + "." + (parts[2].startsWith("A") ? "B" : "A") + parts[2].substring(1));
        var wrongAlgorithm = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.HS256).keyID(keyId).build(), validClaims);
        wrongAlgorithm.sign(new MACSigner(new byte[32]));
        invalid.add(wrongAlgorithm.serialize());

        mvc.perform(get(API + "/me")).andExpect(status().isUnauthorized());
        mvc.perform(get(API + "/me").header(AUTHORIZATION, "Bearer " + grant.access())).andExpect(status().isOk());
        for (String token : invalid) assertUnauthorized(token);
        mvc.perform(options(API + "/me").header(ORIGIN, "https://unrelated.example.test")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(header().doesNotExist(ACCESS_CONTROL_ALLOW_ORIGIN));
    }

    @Test
    void currentRolesOverrideJwtClaimsAndAdminDoesNotInheritCreator() throws Exception {
        Browser browser = browser();
        String email = active(browser);
        jdbc.sql("""
                insert into user_roles (user_id, role_id)
                select u.id, r.id from users u cross join roles r where u.email=? and r.name='ADMIN'
                """).param(email).update();
        Grant grant = login(browser, email, PASSWORD);
        var jwt = decoder.decode(grant.access());
        assertThat(identity.convert(jwt).getAuthorities()).extracting("authority")
                .containsExactlyInAnyOrder("ROLE_USER", "ROLE_MODERATOR", "ROLE_ADMIN");

        jdbc.sql("""
                delete from user_roles ur using users u, roles r
                where ur.user_id=u.id and ur.role_id=r.id and u.email=? and r.name='ADMIN'
                """).param(email).update();
        assertThat(identity.convert(jwt).getAuthorities()).extracting("authority").containsExactly("ROLE_USER");
    }

    @Test
    void bearerAccessUsesEffectiveSuspensionAndSessionWithoutRequiringProfileData() throws Exception {
        Browser browser = browser();
        Grant grant = login(browser, active(browser), PASSWORD);
        var jwt = decoder.decode(grant.access());
        UUID user = UUID.fromString(jwt.getSubject());
        UUID session = UUID.fromString(jwt.getClaimAsString("sid"));
        jdbc.sql("delete from user_profiles where user_id = ?").param(user).update();
        assertThat(identity.convert(jwt).getAuthorities()).extracting("authority").containsExactly("ROLE_USER");

        jdbc.sql("update users set status = 'SUSPENDED', suspended_until = now() + interval '1 hour' where id = ?")
                .param(user).update();
        assertUnauthorized(grant.access());

        jdbc.sql("update users set suspended_until = now() - interval '1 second' where id = ?").param(user).update();
        assertThat(identity.convert(jwt).getAuthorities()).extracting("authority").containsExactly("ROLE_USER");

        jdbc.sql("update auth_sessions set revoked_at = now() where user_id = ? and id = ?").params(user, session).update();
        assertUnauthorized(grant.access());
    }

    @Test
    void deactivationRequiresConfirmationAndPasswordAndRevokesAuthentication() throws Exception {
        Browser browser = browser();
        String email = active(browser);
        String username = email.substring(0, email.indexOf('@'));
        Grant grant = login(browser, email, PASSWORD);
        UUID user = UUID.fromString(decoder.decode(grant.access()).getSubject());
        jdbc.sql("update user_profiles set visibility = 'PUBLIC' where user_id = ?").param(user).update();
        mvc.perform(get("/api/v1/users/" + username)).andExpect(status().isOk());

        mvc.perform(deactivation(browser, grant, PASSWORD, false)).andExpect(status().isBadRequest());
        mvc.perform(deactivation(browser, grant, "incorrect password", true)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("invalid_current_password"));
        mvc.perform(get(API + "/me").header(AUTHORIZATION, "Bearer " + grant.access())).andExpect(status().isOk());

        mvc.perform(deactivation(browser, grant, PASSWORD, true)).andExpect(status().isNoContent())
                .andExpect(header().string(SET_COOKIE, org.hamcrest.Matchers.containsString("Max-Age=0")));
        assertUnauthorized(grant.access());
        assertThat(refresh(browser, grant.refresh()).getResponse().getStatus()).isEqualTo(401);
        perform(browser, "/login", credentials(email, PASSWORD)).andExpect(status().isUnauthorized());
        perform(browser, "/forgot-password", Map.of("email", email)).andExpect(status().isAccepted());
        assertThat(recovery).doesNotContainKey(email);
        mvc.perform(get("/api/v1/users/" + username)).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/users/search").param("q", username)).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        assertThat(jdbc.sql("select status from users where id = ?").param(user).query(String.class).single())
                .isEqualTo("DEACTIVATED");
        assertThat(jdbc.sql("""
                select count(*) from audit_logs where action = 'USER_DEACTIVATED'
                  and target_id = :user and actor_user_id = :user
                """).param("user", user).query(Long.class).single()).isOne();
    }

    @Test
    void simultaneousAdministratorDeactivationPreservesOneUsableAdministrator() throws Exception {
        Browser firstBrowser = browser();
        Browser secondBrowser = browser();
        String firstEmail = active(firstBrowser);
        String secondEmail = active(secondBrowser);
        jdbc.sql("""
                insert into user_roles (user_id, role_id)
                select u.id, r.id from users u cross join roles r
                where u.email in (?, ?) and r.name = 'ADMIN'
                """).params(firstEmail, secondEmail).update();
        Grant first = login(firstBrowser, firstEmail, PASSWORD);
        Grant second = login(secondBrowser, secondEmail, PASSWORD);
        CountDownLatch start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var one = workers.submit(() -> deactivateWhenReady(start, firstBrowser, first));
            var two = workers.submit(() -> deactivateWhenReady(start, secondBrowser, second));
            start.countDown();
            assertThat(List.of(one.get(15, TimeUnit.SECONDS), two.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(204, 409);
        }
        assertThat(jdbc.sql("select count(*) from users where email in (?, ?) and status = 'ACTIVE'")
                .params(firstEmail, secondEmail).query(Long.class).single()).isOne();
        jdbc.sql("""
                delete from user_roles ur using users u, roles r
                where ur.user_id=u.id and ur.role_id=r.id and u.email in (?, ?) and r.name='ADMIN'
                """).params(firstEmail, secondEmail).update();
    }

    private int deactivateWhenReady(CountDownLatch start, Browser browser, Grant grant) throws Exception {
        assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
        var result = mvc.perform(deactivation(browser, grant, PASSWORD, true)).andReturn();
        if (result.getResponse().getStatus() == 409) {
            assertThat(response(result).path("code").asString()).isEqualTo("last_administrator");
        }
        return result.getResponse().getStatus();
    }

    private MockHttpServletRequestBuilder deactivation(Browser browser, Grant grant, String password, boolean confirmed) {
        return csrf(post("/api/v1/users/me/deactivate"), browser)
                .header(AUTHORIZATION, "Bearer " + grant.access())
                .contentType("application/json")
                .content(json.writeValueAsString(Map.of("currentPassword", password, "confirmed", confirmed)));
    }

    private String signFixture(JWTClaimsSet claims, String keyId, String issuer, String audience, Instant issued, Instant expires)
            throws Exception {
        JwtClaimsSet fixture = JwtClaimsSet.builder().issuer(issuer).audience(List.of(audience)).subject(claims.getSubject())
                .id(claims.getJWTID()).claim("sid", claims.getStringClaim("sid"))
                .issuedAt(issued).expiresAt(expires).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).keyId(keyId).build(), fixture))
                .getTokenValue();
    }

    private void assertUnauthorized(String token) throws Exception {
        mvc.perform(get(API + "/me").header(AUTHORIZATION, "Bearer " + token)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("invalid_session"));
    }

    private Browser browser() throws Exception {
        MvcResult result = mvc.perform(get(API + "/csrf")).andExpect(status().isOk()).andReturn();
        assertThat(result.getResponse().getHeader(SET_COOKIE)).contains("CH-API-XSRF=", "Path=/api;", "HttpOnly", "Secure");
        return new Browser(response(result).path("token").asString(), cookie(result, "CH-API-XSRF"));
    }

    private Grant login(Browser browser, String email, String password) throws Exception {
        return grant(perform(browser, "/login", credentials(email, password)).andExpect(status().isOk()).andReturn());
    }

    private Grant grant(MvcResult result) {
        JsonNode data = response(result);
        assertThat(data.has("refreshToken")).isFalse();
        assertThat(data.path("expiresIn").asInt()).isEqualTo(900);
        String attrs = result.getResponse().getHeaders(SET_COOKIE).stream().filter(header -> header.startsWith("CH-REFRESH=")).findFirst().orElseThrow();
        return new Grant(data.path("accessToken").asString(), cookie(result, "CH-REFRESH"), attrs);
    }

    private JsonNode response(MvcResult result) {
        return json.readTree(result.getResponse().getContentAsByteArray());
    }

    private MvcResult refresh(Browser browser, Cookie refresh) throws Exception {
        return mvc.perform(post(API + "/refresh").cookie(browser.csrfCookie(), refresh).header("X-XSRF-TOKEN", browser.csrf()))
                .andReturn();
    }

    private String pending(Browser browser) throws Exception {
        String username = username();
        String email = email(username);
        perform(browser, "/register", registerData(email, username, PASSWORD)).andExpect(status().isAccepted());
        return email;
    }

    private String active(Browser browser) throws Exception {
        String email = pending(browser);
        verify(browser, verification.get(email), 204);
        return email;
    }

    private void verify(Browser browser, String token, int expectedStatus) throws Exception {
        perform(browser, "/verify-email", Map.of("token", token)).andExpect(status().is(expectedStatus));
    }

    private org.springframework.test.web.servlet.ResultActions perform(Browser browser, String path, Map<String, ?> data) throws Exception {
        return mvc.perform(body(browser, path, data));
    }

    private MockHttpServletRequestBuilder body(Browser browser, String path, Map<String, ?> data) {
        return csrf(post(API + path), browser).contentType("application/json").content(json.writeValueAsString(data));
    }

    private static MockHttpServletRequestBuilder csrf(MockHttpServletRequestBuilder request, Browser browser) {
        return request.cookie(browser.csrfCookie()).header("X-XSRF-TOKEN", browser.csrf());
    }

    private static Cookie cookie(MvcResult result, String name) {
        String header = result.getResponse().getHeaders(SET_COOKIE).stream().filter(value -> value.startsWith(name + "="))
                .findFirst().orElseThrow();
        String value = header.substring(name.length() + 1).split(";", 2)[0];
        return new Cookie(name, value);
    }

    private static Map<String, ?> registerData(String email, String username, String password) {
        return Map.of("email", email, "username", username, "displayName", "Test Creator", "password", password,
                "passwordConfirmation", password, "roles", List.of("ADMIN"));
    }

    private static Map<String, String> changeData(String current) {
        return Map.of("currentPassword", current, "password", PASSWORD, "passwordConfirmation", PASSWORD);
    }

    private static Map<String, String> credentials(String email, String password) {
        return Map.of("email", email, "password", password);
    }

    private static String username() { return "test_" + UUID.randomUUID().toString().substring(0, 12).replace("-", ""); }

    private static String email(String username) { return username + "@example.test"; }

    private static <T> List<T> race(java.util.concurrent.Callable<T> request) throws Exception {
        return race(request, request);
    }

    private static <T> List<T> race(java.util.concurrent.Callable<T> a, java.util.concurrent.Callable<T> b) throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var ready = new CountDownLatch(1);
            var first = executor.submit(() -> { ready.await(); return a.call(); });
            var second = executor.submit(() -> { ready.await(); return b.call(); });
            ready.countDown();
            return List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
        }
    }

    private record Browser(String csrf, Cookie csrfCookie) {}

    private record Grant(String access, Cookie refresh, String cookieAttributes) {}
}
