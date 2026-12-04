package com.creatorhub.billing;

import com.creatorhub.auth.security.AccessTokens;
import com.creatorhub.billing.connect.StripeConnectGateway;
import com.creatorhub.billing.connect.StripeConnectGateway.Account;
import com.creatorhub.shared.exception.ApiProblem;
import com.creatorhub.user.GlobalRole;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.HttpHeaders.CACHE_CONTROL;
import static org.springframework.http.HttpHeaders.ORIGIN;
import static org.springframework.http.HttpHeaders.RETRY_AFTER;
import static org.springframework.http.HttpHeaders.SET_COOKIE;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "creatorhub.stripe.enabled=true",
        "creatorhub.stripe.mode=sandbox",
        "creatorhub.stripe.platform-account-id=acct_TestPlatform",
        "creatorhub.stripe.platform-country=PL",
        "creatorhub.stripe.supported-countries=PL",
        "creatorhub.stripe.connect-return-url=http://127.0.0.1:3000/studio/monetization/return",
        "creatorhub.stripe.connect-refresh-url=http://127.0.0.1:3000/studio/monetization/refresh",
        "creatorhub.stripe.refresh-interval=1ms"
})
@Testcontainers
@ActiveProfiles("test")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
class StripeConnectIntegrationTest {
    private static final String API = "/api/v1/creators/me/monetization";
    private static final String WEBHOOK = "/api/v1/webhooks/stripe/connect";
    private static final String FRONTEND = "http://127.0.0.1:3000";
    private static final String PLATFORM = "acct_TestPlatform";
    private static final String FIRST = "acct_TestFirstCreator";
    private static final String SECOND = "acct_TestSecondCreator";
    private static final String SIGNING_SECRET = "whsec_" + UUID.randomUUID().toString().replace("-", "");
    private static final String COUNTRY = "{\"country\":\"PL\"}";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-bookworm");

    @DynamicPropertySource
    static void syntheticSecrets(DynamicPropertyRegistry registry) {
        registry.add("creatorhub.stripe.secret-key", () -> "sk_test_" + UUID.randomUUID().toString().replace("-", ""));
        registry.add("creatorhub.stripe.connect-webhook-secret", () -> SIGNING_SECRET);
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient jdbc;
    @Autowired AccessTokens tokens;
    @MockitoBean StripeConnectGateway stripe;

    @BeforeEach
    void resetFixtures() {
        jdbc.sql("truncate users, stripe_webhook_events cascade").update();
    }

    @Test
    void requiresLiveCreatorRoleEligibilityAndCsrf() throws Exception {
        Identity user = identity("ordinary", "USER");
        Identity admin = identity("administrator", "ADMIN");
        Identity creator = identity("creator", "CREATOR");

        mvc.perform(get(API)).andExpect(status().isUnauthorized());
        read(user).andExpect(status().isForbidden());
        read(admin).andExpect(status().isForbidden());
        change(user, "/connect", COUNTRY).andExpect(status().isForbidden());
        read(creator).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NOT_CONNECTED"))
                .andExpect(jsonPath("$.enabled").value(true)).andExpect(jsonPath("$.supportedCountries[0]").value("PL"))
                .andExpect(jsonPath("$.checkoutAvailable").value(false));
        mvc.perform(post(API + "/connect").contentType(APPLICATION_JSON).content(COUNTRY)
                        .header(AUTHORIZATION, "Bearer " + creator.bearer()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("csrf_invalid"));
        change(creator, "/connect", "{\"country\":\"US\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("stripe_unsupported_country"));
        change(creator, "/connect", "{\"country\":\"PL\",\"stripeAccountId\":\"acct_Imposter\"}")
                .andExpect(status().isBadRequest());
        jdbc.sql("update users set status = 'BANNED' where id = ?").param(creator.userId()).update();
        change(creator, "/connect", COUNTRY).andExpect(status().isUnauthorized());
        verify(stripe, never()).create(any(), any());
    }

    @Test
    void isolatesCreatorMappingsAndNeverExposesProviderIdentityOrTemporaryLinksInSummary() throws Exception {
        Identity first = identity("first", "CREATOR");
        Identity second = identity("second", "CREATOR");
        when(stripe.create(any(), eq("PL"))).thenReturn(unverified(FIRST), unverified(SECOND));
        when(stripe.onboardingLink(FIRST)).thenReturn("https://connect.stripe.com/setup/first");
        when(stripe.dashboardLink(FIRST)).thenReturn("https://connect.stripe.com/express/first");

        change(first, "/connect", COUNTRY).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ONBOARDING_REQUIRED"))
                .andExpect(jsonPath("$.paymentReady").value(false)).andExpect(jsonPath("$.payoutReady").value(false))
                .andExpect(jsonPath("$.stripeAccountId").doesNotExist()).andExpect(jsonPath("$.url").doesNotExist());
        change(first, "/connect", COUNTRY).andExpect(status().isOk());
        change(first, "/connect", "{\"country\":\"US\"}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("stripe_country_locked"));
        read(second).andExpect(jsonPath("$.status").value("NOT_CONNECTED"));
        change(second, "/onboarding-link", null).andExpect(status().isConflict());
        change(second, "/connect", COUNTRY).andExpect(status().isOk());
        change(first, "/onboarding-link", null).andExpect(status().isOk())
                .andExpect(header().string(CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.url").value("https://connect.stripe.com/setup/first"));
        change(first, "/onboarding-link", "{\"returnUrl\":\"https://wrong.example.test\"}")
                .andExpect(status().isBadRequest());
        verify(stripe, times(1)).onboardingLink(FIRST);
        verify(stripe, never()).onboardingLink(SECOND);
        assertThat(providerId(first)).isEqualTo(FIRST);
        assertThat(providerId(second)).isEqualTo(SECOND);
        var mappings = jdbc.sql("""
                select creator_id from creator_stripe_accounts where environment = 'sandbox' and platform_account_id = ?
                """).param(PLATFORM).query(UUID.class).list();
        assertThat(mappings).containsExactlyInAnyOrder(first.creatorId(), second.creatorId());
        verify(stripe, times(2)).create(any(), eq("PL"));
    }

    @Test
    void concurrentCreationAndDatabaseFailureRetainTheOriginalIdempotencyKey() throws Exception {
        Identity first = identity("competing", "CREATOR");
        CountDownLatch providerStarted = new CountDownLatch(1);
        CountDownLatch finishProvider = new CountDownLatch(1);
        List<UUID> reservations = new ArrayList<>();
        when(stripe.create(any(), eq("PL"))).thenAnswer(call -> {
            UUID key = call.getArgument(0);
            synchronized (reservations) {
                reservations.add(key);
            }
            providerStarted.countDown();
            assertThat(finishProvider.await(10, TimeUnit.SECONDS)).isTrue();
            return unverified(FIRST);
        });
        jdbc.sql("""
                alter table creator_stripe_accounts add constraint ck_test_reject_provider_result
                check (stripe_account_id is null)
                """).update();
        int competingStatus;
        try (var workers = Executors.newFixedThreadPool(2)) {
            var winner = workers.submit(() -> responseStatus(change(first, "/connect", COUNTRY)));
            assertThat(providerStarted.await(10, TimeUnit.SECONDS)).isTrue();
            var competitor = workers.submit(() -> responseStatus(change(first, "/connect", COUNTRY)));
            try {
                competingStatus = competitor.get(2, TimeUnit.SECONDS);
            } catch (java.util.concurrent.TimeoutException ignored) {
                // An implementation can serialize same-owner operations until the provider returns.
                competingStatus = 0;
            } finally {
                finishProvider.countDown();
            }
            assertThat(winner.get(10, TimeUnit.SECONDS)).isBetween(500, 599);
            if (competingStatus == 0) {
                competingStatus = competitor.get(10, TimeUnit.SECONDS);
            }
        } finally {
            jdbc.sql("alter table creator_stripe_accounts drop constraint ck_test_reject_provider_result").update();
        }
        assertThat(competingStatus).isIn(200, 409, 429, 500, 503);
        UUID reservation = operationId(first);
        assertThat(providerId(first)).isNull();
        change(first, "/connect", COUNTRY).andExpect(status().isOk());
        assertThat(operationId(first)).isEqualTo(reservation);
        assertThat(providerId(first)).isEqualTo(FIRST);
        assertThat(reservations).hasSizeBetween(2, 3).containsOnly(reservation);
    }

    @Test
    void refreshReportsIndependentReadinessAndFailClosedOnOutageStalenessAndDisconnection() throws Exception {
        Identity creator = connected("sync_creator");
        when(stripe.retrieve(FIRST))
                .thenReturn(Optional.of(new Account(FIRST, "PL", true, false, false, false, false, 0, 0, 1, false)))
                .thenReturn(Optional.of(new Account(FIRST, "PL", true, true, true, true, false, 0, 0, 0, false)))
                .thenReturn(Optional.of(ready(FIRST)))
                .thenThrow(new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "stripe_unavailable", "Test provider unavailable"))
                .thenReturn(Optional.of(ready(FIRST)))
                .thenReturn(Optional.empty());
        when(stripe.dashboardLink(FIRST)).thenReturn("https://connect.stripe.com/express/first");

        change(creator, "/refresh", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("VERIFICATION_PENDING"))
                .andExpect(jsonPath("$.requirements.pendingVerification").value(1));
        change(creator, "/refresh", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentReady").value(true)).andExpect(jsonPath("$.payoutReady").value(false));
        assertReady(change(creator, "/refresh", null));
        change(creator, "/dashboard-link", null).andExpect(status().isOk())
                .andExpect(header().string(CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.url").value("https://connect.stripe.com/express/first"));
        change(creator, "/refresh", null).andExpect(status().isServiceUnavailable());
        read(creator).andExpect(jsonPath("$.status").value("SYNC_ERROR"))
                .andExpect(jsonPath("$.paymentReady").value(false)).andExpect(jsonPath("$.payoutReady").value(false));
        assertReady(change(creator, "/refresh", null));
        jdbc.sql("update creator_stripe_accounts set last_synced_at = now() - interval '1 day' where creator_id = ?")
                .param(creator.creatorId()).update();
        read(creator).andExpect(jsonPath("$.fresh").value(false))
                .andExpect(jsonPath("$.paymentReady").value(false)).andExpect(jsonPath("$.payoutReady").value(false));
        change(creator, "/refresh", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISCONNECTED"))
                .andExpect(jsonPath("$.paymentReady").value(false));
        change(creator, "/onboarding-link", null).andExpect(status().isConflict());
        assertThat(providerId(creator)).isEqualTo(FIRST);
    }

    @Test
    void refreshCooldownKeepsTheLastSuccessfulStatusReadableWithoutCallingStripeAgain() throws Exception {
        Identity creator = connected("cooldown_creator");
        when(stripe.retrieve(FIRST)).thenReturn(Optional.of(ready(FIRST)));
        assertReady(change(creator, "/refresh", null));
        jdbc.sql("update creator_stripe_accounts set last_sync_attempt_at = now() + interval '30 seconds' where creator_id = ?")
                .param(creator.creatorId()).update();

        change(creator, "/refresh", null).andExpect(status().isTooManyRequests())
                .andExpect(header().exists(RETRY_AFTER))
                .andExpect(jsonPath("$.code").value("stripe_rate_limited"));
        assertReady(read(creator));
        verify(stripe, times(1)).retrieve(FIRST);
    }

    @Test
    void validatesWebhookEnvelopeContextSignatureTimestampAndSize() throws Exception {
        String payload = accountEvent("evt_signature", FIRST, false, 1);
        mvc.perform(post(WEBHOOK).contentType(APPLICATION_JSON).content(payload)).andExpect(status().isBadRequest());
        send(payload, signed(payload + " ", Instant.now())).andExpect(status().isBadRequest());
        send(payload, signed(payload, Instant.now().minusSeconds(1_200))).andExpect(status().isBadRequest());
        sendSigned(accountEvent("evt_live", FIRST, true, 1)).andExpect(status().isBadRequest());
        sendSigned(event("evt_wrong", FIRST, "account.updated", false, 1,
                Map.of("object", "account", "id", SECOND))).andExpect(status().isBadRequest());
        sendSigned(event("evt_ignored", FIRST, "invoice.paid", false, 1,
                Map.of("object", "invoice", "id", "in_Fixture"))).andExpect(status().isNoContent());
        sendSigned(" ".repeat(65_537)).andExpect(status().isPayloadTooLarge());
        String unknown = accountEvent("evt_unknown", "acct_NoLocalMapping", false, 1);
        sendSigned(unknown).andExpect(status().isNoContent());
        assertThat(eventStatus("evt_unknown")).isEqualTo("IGNORED");
        assertThat(jdbc.sql("select count(*) from stripe_webhook_events").query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from creator_stripe_accounts").query(Long.class).single()).isZero();
        verify(stripe, never()).retrieve(any());
    }

    @Test
    void webhookDuplicatesReconcileOnceFailedDeliveryRetriesAndOutOfOrderSnapshotsDoNotRollBackState() throws Exception {
        Identity creator = connected("webhook_owner");
        when(stripe.retrieve(FIRST)).thenReturn(Optional.of(ready(FIRST)))
                .thenThrow(new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "stripe_unavailable", "Test provider unavailable"))
                .thenReturn(Optional.of(ready(FIRST)));

        String duplicate = accountEvent("evt_duplicate", FIRST, false, 30);
        assertThat(race(() -> responseStatus(sendSigned(duplicate)), () -> responseStatus(sendSigned(duplicate))))
                .containsOnly(204, 503).contains(204);
        sendSigned(duplicate).andExpect(status().isNoContent());
        assertThat(attempts("evt_duplicate")).isEqualTo(1);
        assertReady(read(creator));

        String old = accountEvent("evt_old", FIRST, false, 10);
        sendSigned(old).andExpect(status().isServiceUnavailable());
        assertThat(eventStatus("evt_old")).isEqualTo("FAILED");
        assertThat(attempts("evt_old")).isEqualTo(1);
        sendSigned(old).andExpect(status().isNoContent());
        assertThat(eventStatus("evt_old")).isEqualTo("PROCESSED");
        assertThat(attempts("evt_old")).isEqualTo(2);
        assertReady(read(creator));

        sendSigned(event("evt_deauth", FIRST, "account.application.deauthorized", false, 50,
                Map.of("object", "application", "id", "ca_Fixture"))).andExpect(status().isNoContent());
        read(creator).andExpect(jsonPath("$.status").value("DISCONNECTED"))
                .andExpect(jsonPath("$.paymentReady").value(false)).andExpect(jsonPath("$.payoutReady").value(false));
        sendSigned(accountEvent("evt_old_after_disconnect", FIRST, false, 20)).andExpect(status().isNoContent());
        read(creator).andExpect(jsonPath("$.status").value("DISCONNECTED"));
        assertThat(providerId(creator)).isEqualTo(FIRST);
    }

    @Test
    void databaseRejectsDuplicateCreatorOrProviderIdentityUnknownCreatorAndDuplicateWebhook() throws Exception {
        Identity creator = connected("constraints");
        Identity second = identity("other_constraints", "CREATOR");
        assertThatThrownBy(() -> insertMapping(creator.creatorId(), SECOND))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertMapping(second.creatorId(), FIRST))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertMapping(UUID.randomUUID(), SECOND))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.sql("delete from creator_profiles where id = ?")
                .param(creator.creatorId()).update()).isInstanceOf(DataIntegrityViolationException.class);
        sendSigned(accountEvent("evt_unique", "acct_Unknown", false, 1)).andExpect(status().isNoContent());
        assertThatThrownBy(() -> jdbc.sql("""
                insert into stripe_webhook_events (id, environment, platform_account_id, stripe_event_id,
                    event_type, stripe_account_id, status, received_at)
                values (?, 'sandbox', ?, 'evt_unique', 'account.updated', 'acct_Unknown', 'RECEIVED', now())
                """).params(UUID.randomUUID(), PLATFORM).update()).isInstanceOf(DataIntegrityViolationException.class);
    }

    private Identity connected(String username) throws Exception {
        Identity creator = identity(username, "CREATOR");
        when(stripe.create(any(), eq("PL"))).thenReturn(unverified(FIRST));
        change(creator, "/connect", COUNTRY).andExpect(status().isOk());
        return creator;
    }

    private void insertMapping(UUID creatorId, String accountId) {
        jdbc.sql("""
                insert into creator_stripe_accounts
                    (id, creator_id, environment, platform_account_id, stripe_account_id, country, status, created_at, updated_at)
                values (?, ?, 'sandbox', ?, ?, 'PL', 'ONBOARDING_REQUIRED', now(), now())
                """).params(UUID.randomUUID(), creatorId, PLATFORM, accountId).update();
    }

    private String providerId(Identity creator) {
        return jdbc.sql("select stripe_account_id from creator_stripe_accounts where creator_id = ? and stripe_account_id is not null")
                .param(creator.creatorId()).query(String.class).optional().orElse(null);
    }

    private UUID operationId(Identity creator) {
        return jdbc.sql("select id from creator_stripe_accounts where creator_id = ?")
                .param(creator.creatorId()).query(UUID.class).single();
    }

    private String eventStatus(String eventId) {
        return jdbc.sql("select status from stripe_webhook_events where stripe_event_id = ?")
                .param(eventId).query(String.class).single();
    }

    private Integer attempts(String eventId) {
        return jdbc.sql("select attempts from stripe_webhook_events where stripe_event_id = ?")
                .param(eventId).query(Integer.class).single();
    }

    private ResultActions read(Identity account) throws Exception {
        return mvc.perform(get(API).header(AUTHORIZATION, "Bearer " + account.bearer()));
    }

    private ResultActions change(Identity account, String path, String content) throws Exception {
        var csrf = mvc.perform(get("/api/v1/auth/csrf")).andExpect(status().isOk()).andReturn().getResponse();
        String cookieName = "CH-API-XSRF";
        String cookieValue = csrf.getHeader(SET_COOKIE).split(";", 2)[0].substring(cookieName.length() + 1);
        MockHttpServletRequestBuilder request = post(API + path).cookie(new Cookie(cookieName, cookieValue))
                .header("X-XSRF-TOKEN", json.readTree(csrf.getContentAsByteArray()).path("token").asString())
                .header(AUTHORIZATION, "Bearer " + account.bearer()).header(ORIGIN, FRONTEND);
        if (content != null) {
            request.contentType(APPLICATION_JSON).content(content);
        }
        return mvc.perform(request);
    }

    private void assertReady(ResultActions response) throws Exception {
        response.andExpect(status().isOk()).andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.paymentReady").value(true)).andExpect(jsonPath("$.payoutReady").value(true))
                .andExpect(jsonPath("$.checkoutAvailable").value(false));
    }

    private ResultActions send(String payload, String signature) throws Exception {
        return mvc.perform(post(WEBHOOK).contentType(APPLICATION_JSON).header("Stripe-Signature", signature).content(payload));
    }

    private ResultActions sendSigned(String payload) throws Exception {
        return send(payload, signed(payload, Instant.now()));
    }

    private String accountEvent(String id, String account, boolean live, long created) {
        return event(id, account, "account.updated", live, created,
                Map.of("object", "account", "id", account, "charges_enabled", false));
    }

    private String event(String id, String account, String type, boolean live, long created, Map<String, ?> object) {
        return json.writeValueAsString(Map.of("object", "event", "id", id, "account", account,
                "type", type, "livemode", live, "created", created, "data", Map.of("object", object)));
    }

    private static String signed(String payload, Instant timestamp) throws Exception {
        long seconds = timestamp.getEpochSecond();
        Mac signer = Mac.getInstance("HmacSHA256");
        signer.init(new SecretKeySpec(SIGNING_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] digest = signer.doFinal((seconds + "." + payload).getBytes(StandardCharsets.UTF_8));
        return "t=" + seconds + ",v1=" + HexFormat.of().formatHex(digest);
    }

    private static int responseStatus(ResultActions actions) {
        return actions.andReturn().getResponse().getStatus();
    }

    private static List<Integer> race(Callable<Integer> first, Callable<Integer> second) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var one = workers.submit(() -> { start.await(); return first.call(); });
            var two = workers.submit(() -> { start.await(); return second.call(); });
            start.countDown();
            return List.of(one.get(15, TimeUnit.SECONDS), two.get(15, TimeUnit.SECONDS));
        }
    }

    private Identity identity(String username, String role) {
        UUID user = UUID.randomUUID();
        UUID session = UUID.randomUUID();
        UUID creator = "CREATOR".equals(role) ? UUID.randomUUID() : null;
        jdbc.sql("insert into users(id, email, username, password_hash, status) values(?, ?, ?, ?, 'ACTIVE')")
                .params(user, username + "@example.test", username, "{test}fixture-digest-unused-for-authentication").update();
        jdbc.sql("insert into user_roles(user_id, role_id) select ?, id from roles where name in ('USER', ?)")
                .params(user, role).update();
        Instant now = Instant.now();
        jdbc.sql("""
                insert into auth_sessions(id, user_id, family_id, created_at, expires_at, last_activity_at)
                values (?, ?, ?, ?, ?, ?)
                """).params(session, user, session, now.atOffset(ZoneOffset.UTC), now.plusSeconds(3600).atOffset(ZoneOffset.UTC),
                now.atOffset(ZoneOffset.UTC)).update();
        if (creator != null) {
            jdbc.sql("""
                    insert into creator_profiles(id, user_id, slug, display_name, onboarding_rules_version, onboarding_accepted_at)
                    values (?, ?, ?, ?, 'creator-guidelines-v1', now())
                    """).params(creator, user, username.replace('_', '-'), username).update();
        }
        return new Identity(user, creator, tokens.issue(user, session, Set.of(GlobalRole.USER), now));
    }

    private static Account unverified(String id) {
        return new Account(id, "PL", false, false, false, false, false, 2, 0, 0, false);
    }

    private static Account ready(String id) {
        return new Account(id, "PL", true, true, true, true, true, 0, 0, 0, false);
    }

    private record Identity(UUID userId, UUID creatorId, String bearer) {}
}
