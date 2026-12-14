package com.creatorhub.billing.payment;

import com.creatorhub.auth.security.AccessTokens;
import com.creatorhub.billing.checkout.StripeCheckoutGateway;
import com.creatorhub.billing.checkout.StripeCheckoutGateway.Session;
import com.creatorhub.billing.checkout.StripeCheckoutGateway.SessionRequest;
import com.creatorhub.billing.connect.ConnectReconciliation;
import com.creatorhub.billing.connect.StripeConnectGateway;
import com.creatorhub.billing.entitlement.PaidMembershipEntitlements;
import com.creatorhub.billing.subscription.SubscriptionLifecycle;
import com.creatorhub.user.GlobalRole;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.HttpHeaders.ORIGIN;
import static org.springframework.http.HttpHeaders.SET_COOKIE;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "creatorhub.stripe.enabled=true", "creatorhub.stripe.mode=sandbox", "creatorhub.stripe.platform-account-id=acct_CheckoutPlatform",
        "creatorhub.stripe.platform-country=PL", "creatorhub.stripe.supported-countries=PL", "creatorhub.stripe.checkout.enabled=true"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Testcontainers
class StripeCheckoutIntegrationTest {
    private static final String PLATFORM = "acct_CheckoutPlatform";
    private static final String CHECKOUT = "/api/v1/billing/checkout/sessions";
    private static final String WEBHOOK = "/api/v1/webhooks/stripe/platform";
    private static final String ANALYTICS = "/api/v1/creators/me/analytics";
    private static final String SECRET = "whsec_" + compact(UUID.randomUUID());

    @Container @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-bookworm");

    @DynamicPropertySource
    static void stripeSettings(DynamicPropertyRegistry registry) {
        registry.add("creatorhub.stripe.secret-key", () -> "sk_test_" + compact(UUID.randomUUID()));
        registry.add("creatorhub.stripe.connect-webhook-secret", () -> "whsec_" + compact(UUID.randomUUID()));
        registry.add("creatorhub.stripe.checkout.platform-webhook-secret", () -> SECRET);
    }

    @MockitoBean StripeConnectGateway connect;
    @MockitoBean StripeCheckoutGateway checkout;
    @MockitoBean InitialPaymentStripe payments;
    @MockitoBean SubscriptionLifecycle lifecycle;
    @MockitoBean RecurringInvoiceStripe invoices;
    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired ObjectMapper json;
    @Autowired PlatformPaymentInbox inbox;
    @Autowired ConnectReconciliation connectReconciliation;
    @Autowired PaidMembershipEntitlements entitlements;
    @Autowired AccessTokens tokens;
    @Autowired PasswordEncoder passwordEncoder;

    @BeforeEach
    void simulateCheckoutProvider() {
        when(checkout.product(any(), any(), anyString(), isNull())).thenAnswer(call -> "prod_" + compact(call.getArgument(0)));
        when(checkout.price(any(), any(), anyString(), anyLong(), anyString(), anyString(), isNull()))
                .thenAnswer(call -> "price_" + compact(call.getArgument(0)));
        when(checkout.customer(any(), any())).thenAnswer(call -> "cus_" + compact(call.getArgument(0)));
        when(checkout.createSession(any())).thenAnswer(call -> {
            SessionRequest request = call.getArgument(0);
            String id = sessionId(request.checkoutId());
            return new Session(id, false, "subscription", "open", "unpaid", request.customer(), request.checkoutId().toString(),
                    request.checkoutId().toString(), 500L, "pln", request.expiresAt(), "https://checkout.stripe.com/g/pay/" + id + "#fixture",
                    request.price(), 1L);
        });
    }

    @Test
    void reconstructsPriceAndDestinationAndRestrictsCheckoutToTheSubscriber() throws Exception {
        Fixture fixture = fixture();
        mvc.perform(post(CHECKOUT).contentType(APPLICATION_JSON).content(priceBody(fixture.price())))
                .andExpect(status().isForbidden());
        write(fixture.buyer(), CHECKOUT, Map.of("tierPriceId", fixture.price(), "amountMinor", 1))
                .andExpect(status().isBadRequest());
        write(fixture.creator(), CHECKOUT, Map.of("tierPriceId", fixture.price())).andExpect(status().isConflict());
        UUID id = start(fixture);
        mvc.perform(get(CHECKOUT + "/" + id).header(AUTHORIZATION, bearer(fixture.stranger())))
                .andExpect(status().isNotFound());
        read(fixture, id).andExpect(status().isOk()).andExpect(jsonPath("$.url").doesNotExist());
        var storedDestination = jdbc.sql("select destination_account_id from checkout_sessions where id = ?")
                .param(id).query(String.class).single();
        assertThat(storedDestination).isEqualTo(fixture.destination());
        jdbc.sql("update users set status = 'BANNED' where id = ?").param(fixture.stranger().id()).update();
        write(fixture.stranger(), CHECKOUT, Map.of("tierPriceId", fixture.price())).andExpect(status().isUnauthorized());
        verify(checkout, times(1)).createSession(any());
    }

    @Test
    void refreshesStalePublishedDestinationsWithoutOpeningCheckoutOrCallingStripeFromPublicReads() throws Exception {
        Fixture published = fixture("USD", 1_000);
        Fixture restricted = fixture("USD", 1_000);
        Fixture hidden = fixture();
        jdbc.sql("""
                insert into tier_prices(id,tier_id,creator_id,billing_interval,amount_minor,currency,version_number)
                select gen_random_uuid(),tier_id,creator_id,'YEARLY',4000,'USD',1 from tier_prices where id = ?
                """).param(published.price()).update();
        jdbc.sql("update users set status = 'BANNED' where id = ?").param(hidden.creator().id()).update();
        jdbc.sql("""
                update creator_stripe_accounts set last_synced_at = now() - interval '16 minutes'
                where stripe_account_id in (?, ?, ?)
                """).params(published.destination(), restricted.destination(), hidden.destination()).update();
        when(connect.retrieve(restricted.destination())).thenReturn(Optional.of(new StripeConnectGateway.Account(
                restricted.destination(), "PL", true, true, true, true, true, 0, 0, 0, true)));

        publicOffers(published).andExpect(status().isOk())
                .andExpect(jsonPath("$.tiers[0].monthlyPrice.checkoutAvailable").value(false))
                .andExpect(jsonPath("$.tiers[0].yearlyPrice.checkoutAvailable").value(false));
        verify(connect, never()).retrieve(any());

        connectReconciliation.refreshDueCheckoutDestinations(3);
        connectReconciliation.refreshDueCheckoutDestinations(3);

        publicOffers(published).andExpect(status().isOk())
                .andExpect(jsonPath("$.tiers[0].monthlyPrice.checkoutAvailable").value(true))
                .andExpect(jsonPath("$.tiers[0].monthlyPrice.currency").value("USD"))
                .andExpect(jsonPath("$.tiers[0].yearlyPrice.checkoutAvailable").value(true));
        publicOffers(restricted).andExpect(status().isOk())
                .andExpect(jsonPath("$.tiers[0].monthlyPrice.checkoutAvailable").value(false));
        verify(connect, times(1)).retrieve(published.destination());
        verify(connect, times(1)).retrieve(restricted.destination());
        verify(connect, never()).retrieve(hidden.destination());
        verify(checkout, never()).createSession(any());
    }

    @Test
    void startsAnEligibleUsdOfferAndBlocksSimultaneousCurrenciesForOneBuyer() throws Exception {
        Fixture pln = fixture();
        Fixture usd = fixture("USD", 1_000);
        start(pln);
        write(pln.buyer(), CHECKOUT, Map.of("tierPriceId", usd.price()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("billing_checkout_currency_conflict"));
        verify(checkout, times(1)).createSession(any());

        doAnswer(call -> {
            SessionRequest request = call.getArgument(0);
            String id = sessionId(request.checkoutId());
            return new Session(id, false, "subscription", "open", "unpaid", request.customer(), request.checkoutId().toString(),
                    request.checkoutId().toString(), 1_000L, "usd", request.expiresAt(), "https://checkout.stripe.com/g/pay/" + id,
                    request.price(), 1L);
        }).when(checkout).createSession(any());
        write(usd.buyer(), CHECKOUT, Map.of("tierPriceId", usd.price()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.currency").value("USD"))
                .andExpect(jsonPath("$.amountMinor").value(1_000));
        verify(checkout).price(any(), eq(usd.price()), anyString(), eq(1_000L), eq("USD"), eq("MONTHLY"), isNull());
    }

    private ResultActions publicOffers(Fixture fixture) throws Exception {
        return mvc.perform(get("/api/v1/creators/{slug}/tiers", creatorSlug(fixture)));
    }

    private String creatorSlug(Fixture fixture) {
        return jdbc.sql("select slug from creator_profiles where user_id = ?")
                .param(fixture.creator().id()).query(String.class).single();
    }

    @Test
    void ownerAnalyticsPreservesCollectionsWhileOnlyFreshOrdinaryCoverageCounts() throws Exception {
        Coverage coverage = paidCoverage(Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(40));
        Fixture fixture = coverage.fixture();
        jdbc.sql("insert into creator_follows(creator_id,follower_user_id) values (?,?)")
                .params(coverage.creator(), fixture.buyer().id()).update();
        jdbc.sql("update stripe_subscriptions set cancel_at_period_end=true where checkout_id=?")
                .param(coverage.checkout()).update();
        jdbc.sql("update membership_tiers set status='ARCHIVED', archived_at=now() where id=?").param(coverage.tier()).update();
        webhook(invoiceEvent("evt_analytics_replay" + compact(coverage.checkout()), coverage.checkout(), coverage.payment().invoiceId(),
                "sub_" + compact(coverage.checkout()), "invoice.paid")).andExpect(status().isNoContent());

        analytics(fixture.creator(), "/overview?currency=PLN")
                .andExpect(status().isOk()).andExpect(jsonPath("$.financialHistoryStatus").value("CURRENT"))
                .andExpect(jsonPath("$.revenue[0].grossMinor").value("500"))
                .andExpect(jsonPath("$.revenue[0].platformFeesMinor").value("50"))
                .andExpect(jsonPath("$.revenue[0].afterPlatformFeesMinor").value("450"))
                .andExpect(jsonPath("$.revenue[0].recurring.mrrMinor").value("500"))
                .andExpect(jsonPath("$.revenue[0].recurring.arrMinor").value("6000"))
                .andExpect(jsonPath("$.members.scheduledCancellations").value(1))
                .andExpect(jsonPath("$.members.newPaidMembers").value(1))
                .andExpect(jsonPath("$.audience.paidFollowers").value(1))
                .andExpect(jsonPath("$.audience.uniqueCurrentAudience").value(1))
                .andExpect(jsonPath("$.tiers[0].status").value("ARCHIVED"));
        var emptyOwner = fixture("USD", 1_000).creator();
        analytics(emptyOwner, "/overview?creatorId=" + coverage.creator())
                .andExpect(status().isOk()).andExpect(jsonPath("$.revenue[0].currency").value("USD"))
                .andExpect(jsonPath("$.revenue[0].grossMinor").value("0"))
                .andExpect(jsonPath("$.members.active").value(0));

        jdbc.sql("update stripe_invoices set financial_verified_at = now() - interval '62 minutes' where stripe_invoice_id=?")
                .param(coverage.payment().invoiceId()).update();
        analytics(fixture.creator(), "/overview").andExpect(status().isOk())
                .andExpect(jsonPath("$.members.snapshotStatus").value("PARTIAL"))
                .andExpect(jsonPath("$.members.active").value(0))
                .andExpect(jsonPath("$.revenue[0].grossMinor").value("500"))
                .andExpect(jsonPath("$.revenue[0].recurring.mrrMinor").doesNotExist());

        jdbc.sql("update stripe_invoices set provider_test_clock = true where stripe_invoice_id=?")
                .param(coverage.payment().invoiceId()).update();
        analytics(fixture.creator(), "/overview").andExpect(status().isOk())
                .andExpect(jsonPath("$.revenue[0].grossMinor").value("0"))
                .andExpect(jsonPath("$.members.newPaidMembers").value(0))
                .andExpect(jsonPath("$.members.active").value(0));

        jdbc.sql("update stripe_invoices set provider_test_clock = null, financial_validity = 'UNKNOWN' where stripe_invoice_id=?")
                .param(coverage.payment().invoiceId()).update();
        analytics(fixture.creator(), "/overview").andExpect(status().isOk())
                .andExpect(jsonPath("$.financialHistoryStatus").value("PARTIAL"))
                .andExpect(jsonPath("$.revenue[0].grossMinor").value("0"))
                .andExpect(jsonPath("$.revenue[0].payments").value(0))
                .andExpect(jsonPath("$.members.newPaidMembers").value(0));
    }

    @Test
    void administrativeFinanceSeparatesCurrenciesAndDisclosesIncompleteEvidence() throws Exception {
        Identity admin = identity("financial_admin", false);
        jdbc.sql("insert into user_roles(user_id,role_id) select ?,id from roles where name='ADMIN'")
                .param(admin.id()).update();
        Instant start = Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(40);
        var pln = paidCoverage(start);
        var usd = paidCoverage(start, fixture("USD", 1_000), "usd", 1_000);
        jdbc.sql("update stripe_initial_payments set paid_at = timestamp '2001-01-02 12:00:00' at time zone 'UTC' where stripe_invoice_id in (?,?)")
                .params(pln.payment().invoiceId(), usd.payment().invoiceId()).update();
        String report = "/api/v1/admin/financial-overview?from=2001-01-02&to=2001-01-02";

        mvc.perform(get(report).header(AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.from").value("2001-01-02"))
                .andExpect(jsonPath("$.to").value("2001-01-02"))
                .andExpect(jsonPath("$.availability").value("CURRENT"))
                .andExpect(jsonPath("$.membershipAvailability").value("CURRENT"))
                .andExpect(jsonPath("$.currencies[0].currency").value("PLN"))
                .andExpect(jsonPath("$.currencies[0].grossMinor").value("500"))
                .andExpect(jsonPath("$.currencies[0].platformFeesMinor").value("50"))
                .andExpect(jsonPath("$.currencies[0].afterPlatformFeesMinor").value("450"))
                .andExpect(jsonPath("$.currencies[0].payments").value(1))
                .andExpect(jsonPath("$.currencies[1].currency").value("USD"))
                .andExpect(jsonPath("$.currencies[1].grossMinor").value("1000"))
                .andExpect(jsonPath("$.currencies[1].platformFeesMinor").value("50"))
                .andExpect(jsonPath("$.currencies[1].afterPlatformFeesMinor").value("950"))
                .andExpect(jsonPath("$.currencies[1].payments").value(1));

        jdbc.sql("update stripe_invoices set provider_test_clock = true where stripe_invoice_id = ?")
                .param(usd.payment().invoiceId()).update();
        mvc.perform(get(report).header(AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availability").value("CURRENT"))
                .andExpect(jsonPath("$.currencies[?(@.grossMinor == '1000')]").isEmpty());

        jdbc.sql("update stripe_invoices set provider_test_clock = null, financial_validity = 'UNKNOWN' where stripe_invoice_id = ?")
                .param(usd.payment().invoiceId()).update();
        jdbc.sql("update stripe_initial_payments set application_fee_minor = null where stripe_invoice_id = ?")
                .param(pln.payment().invoiceId()).update();
        mvc.perform(get(report).header(AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availability").value("PARTIAL"))
                .andExpect(jsonPath("$.currencies[0].grossMinor").value("500"))
                .andExpect(jsonPath("$.currencies[0].platformFeesMinor").doesNotExist())
                .andExpect(jsonPath("$.currencies[0].afterPlatformFeesMinor").doesNotExist());
    }

    @Test
    void analyticsExportsSafeOwnerDataAndExcludesHiddenDiscussionAndBookmarks() throws Exception {
        Fixture fixture = fixture();
        UUID creator = jdbc.sql("select id from creator_profiles where user_id=?").param(fixture.creator().id()).query(UUID.class).single();
        UUID postId = discussionPost(creator, "analytics-test", "PUBLIC");
        jdbc.sql("update posts set title='=SUM(1,2)' where id=?").param(postId).update();
        jdbc.sql("insert into post_likes(post_id,user_id) values (?,?)").params(postId, fixture.buyer().id()).update();
        jdbc.sql("insert into post_likes(post_id,user_id,created_at) values (?,?,null)").params(postId, fixture.stranger().id()).update();
        jdbc.sql("insert into post_bookmarks(post_id,user_id,saved_at) values (?,?,now())")
                .params(postId, fixture.buyer().id()).update();
        UUID visible = UUID.randomUUID();
        UUID hidden = UUID.randomUUID();
        jdbc.sql("insert into comments(id,post_id,author_id,body,created_at) values (?,?,?,'Visible',now())")
                .params(visible, postId, fixture.buyer().id()).update();
        jdbc.sql("insert into comments(id,post_id,author_id,body,created_at,status,hidden_at) values (?,?,?,'Hidden',now(),'HIDDEN',now())")
                .params(hidden, postId, fixture.buyer().id()).update();
        for (UUID parent : List.of(visible, hidden)) {
            jdbc.sql("insert into comments(id,post_id,parent_id,author_id,body,created_at) values (?,?,?,?,'Reply',now())")
                    .params(UUID.randomUUID(), postId, parent, fixture.buyer().id()).update();
        }
        analytics(fixture.creator(), "/overview?days=7").andExpect(status().isOk())
                .andExpect(jsonPath("$.content.likes").value(1))
                .andExpect(jsonPath("$.content.undatedLikes").value(1))
                .andExpect(jsonPath("$.content.comments").value(1))
                .andExpect(jsonPath("$.content.replies").value(1))
                .andExpect(jsonPath("$.content.bookmarks").doesNotExist());
        var csv = analytics(fixture.creator(), "/export?report=content").andExpect(status().isOk())
                .andReturn().getResponse();
        assertThat(csv.getHeader("Cache-Control")).contains("no-store");
        assertThat(csv.getContentType()).startsWith("text/csv");
        assertThat(csv.getContentAsString()).contains("\"'=SUM(1,2)\"").doesNotContain("bookmark", "Visible", "Reply");
        analytics(fixture.buyer(), "/overview").andExpect(status().isForbidden());
        jdbc.sql("insert into user_roles(user_id,role_id) select ?,id from roles where name='ADMIN'").param(fixture.buyer().id()).update();
        analytics(fixture.buyer(), "/export").andExpect(status().isForbidden());
        mvc.perform(get(ANALYTICS + "/overview")).andExpect(status().isUnauthorized());
        analytics(fixture.creator(), "/overview?timezone=not-a-zone").andExpect(status().isBadRequest());
        jdbc.sql("update users set status='BANNED' where id=?").param(fixture.creator().id()).update();
        analytics(fixture.creator(), "/export").andExpect(status().isUnauthorized());
    }

    private ResultActions analytics(Identity identity, String path) throws Exception {
        return mvc.perform(get(ANALYTICS + path).header(AUTHORIZATION, bearer(identity)));
    }

    @Test
    void recordsOneVerifiedInitialPaymentForDuplicateAndOutOfOrderEvents() throws Exception {
        Fixture fixture = fixture();
        UUID id = start(fixture);
        read(fixture, id).andExpect(jsonPath("$.status").value("OPEN"));
        String suffix = compact(id);
        var proof = new PaymentEvidence(sessionId(id), "PAYMENT_CONFIRMED", Instant.now().plusSeconds(3600),
                new PaymentEvidence.Subscription("sub_" + suffix, "active"),
                new PaymentEvidence.Payment("in_" + suffix, "inpay_" + suffix, "pi_" + suffix, "ch_" + suffix,
                        "tr_" + suffix, "fee_" + suffix, 50L, Instant.now()));
        when(payments.read(any(), eq(sessionId(id)), isNull())).thenReturn(Optional.of(proof));
        String event = event("evt_" + suffix, id, "checkout.session.completed", false);
        mvc.perform(post(WEBHOOK).contentType(APPLICATION_JSON).content(event)).andExpect(status().isBadRequest());
        webhook(event("evt_live" + suffix, id, "checkout.session.completed", true)).andExpect(status().isBadRequest());
        webhook(event).andExpect(status().isNoContent());
        webhook(event).andExpect(status().isNoContent());
        webhook(event("evt_late" + suffix, id, "checkout.session.expired", false)).andExpect(status().isNoContent());
        read(fixture, id).andExpect(jsonPath("$.status").value("PAYMENT_CONFIRMED"));
        assertThat(jdbc.sql("select count(*) from stripe_initial_payments where stripe_invoice_id = ?")
                .param("in_" + suffix).query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select attempts from stripe_platform_webhook_events where stripe_event_id = ?")
                .param("evt_" + suffix).query(Integer.class).single()).isEqualTo(1);
        verify(payments, times(1)).read(any(), eq(sessionId(id)), isNull());
        mvc.perform(get("/api/v1/users/me/payments").header(AUTHORIZATION, bearer(fixture.buyer())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
        mvc.perform(get("/api/v1/users/me/payments").header(AUTHORIZATION, bearer(fixture.stranger())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));

        Fixture otherCreator = fixture();
        write(fixture.buyer(), CHECKOUT, Map.of("tierPriceId", fixture.price())).andExpect(status().isConflict());
        write(fixture.buyer(), CHECKOUT, Map.of("tierPriceId", otherCreator.price()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("OPEN"));
    }

    @Test
    void competingOffersProduceExactlyOnePayableCheckoutAndOneCustomer() throws Exception {
        Fixture fixture = fixture();
        UUID alternate = UUID.randomUUID();
        jdbc.sql("""
                insert into tier_prices(id,tier_id,creator_id,billing_interval,amount_minor,currency,version_number)
                select ?,tier_id,creator_id,'YEARLY',500,'PLN',1 from tier_prices where id=?
                """).params(alternate, fixture.price()).update();
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var monthly = pool.submit(() -> {
                start.await();
                return write(fixture.buyer(), CHECKOUT, Map.of("tierPriceId", fixture.price()))
                        .andReturn().getResponse().getStatus();
            });
            var yearly = pool.submit(() -> {
                start.await();
                return write(fixture.buyer(), CHECKOUT, Map.of("tierPriceId", alternate))
                        .andReturn().getResponse().getStatus();
            });
            start.countDown();
            assertThat(Set.of(monthly.get(20, TimeUnit.SECONDS), yearly.get(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        }
        assertThat(jdbc.sql("select count(*) from checkout_sessions where subscriber_user_id = ? and status = 'OPEN'")
                .param(fixture.buyer().id()).query(Long.class).single()).isEqualTo(1);
        verify(checkout, times(1)).customer(any(), eq(fixture.buyer().id()));
        verify(checkout, times(1)).createSession(any());
    }

    @Test
    void persistsIncomingEventBeforeRetryingAnEventuallyVisiblePayment() throws Exception {
        Fixture fixture = fixture();
        UUID id = start(fixture);
        String suffix = compact(id);
        String eventId = "evt_retry" + suffix;
        String delivery = event(eventId, id, "checkout.session.completed", false);
        when(payments.read(any(), eq(sessionId(id)), isNull())).thenReturn(Optional.empty());

        webhook(delivery).andExpect(status().isServiceUnavailable());
        assertThat(jdbc.sql("select status from stripe_platform_webhook_events where stripe_event_id = ?")
                .param(eventId).query(String.class).single()).isEqualTo("FAILED");
        read(fixture, id).andExpect(jsonPath("$.status").value("OPEN"));

        var proof = new PaymentEvidence(sessionId(id), "PAYMENT_CONFIRMED", Instant.now().plusSeconds(3600),
                new PaymentEvidence.Subscription("sub_" + suffix, "active"),
                new PaymentEvidence.Payment("in_" + suffix, "inpay_" + suffix, "pi_" + suffix, "ch_" + suffix,
                        "tr_" + suffix, "fee_" + suffix, 50L, Instant.now()));
        when(payments.read(any(), eq(sessionId(id)), isNull())).thenReturn(Optional.of(proof));
        webhook(delivery).andExpect(status().isNoContent());
        assertThat(jdbc.sql("select status || ':' || attempts from stripe_platform_webhook_events where stripe_event_id = ?")
                .param(eventId).query(String.class).single()).isEqualTo("PROCESSED:2");
        read(fixture, id).andExpect(jsonPath("$.status").value("PAYMENT_CONFIRMED"));
    }

    @Test
    void rejectsRetiredOffersBeforeAnyProviderCreation() throws Exception {
        Fixture fixture = fixture();
        jdbc.sql("""
                insert into tier_prices(tier_id,creator_id,billing_interval,amount_minor,currency,version_number)
                select tier_id,creator_id,'YEARLY',1000,'PLN',1 from tier_prices where id=?
                """).param(fixture.price()).update();
        jdbc.sql("update tier_prices set retired_at = now() where id = ?").param(fixture.price()).update();
        write(fixture.buyer(), CHECKOUT, Map.of("tierPriceId", fixture.price()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("billing_price_unavailable"));
        verify(checkout, times(0)).createSession(any());
    }

    @Test
    void reconcilesFailedRenewalThenVerifiedRecoveryWithoutDuplicateCoverage() throws Exception {
        Fixture fixture = fixture();
        UUID id = start(fixture);
        String suffix = compact(id);
        String providerSubscription = "sub_" + suffix;
        var initial = new PaymentEvidence(sessionId(id), "PAYMENT_CONFIRMED", Instant.now().plusSeconds(3600),
                new PaymentEvidence.Subscription(providerSubscription, "active"),
                new PaymentEvidence.Payment("in_" + suffix, "inpay_" + suffix, "pi_" + suffix, "ch_" + suffix,
                        "tr_" + suffix, "fee_" + suffix, 50L, Instant.now()));
        when(payments.read(any(), eq(sessionId(id)), isNull())).thenReturn(Optional.of(initial));
        webhook(event("evt_initial" + suffix, id, "checkout.session.completed", false)).andExpect(status().isNoContent());
        UUID membershipId = jdbc.sql("select id from stripe_subscriptions where checkout_id = ?")
                .param(id).query(UUID.class).single();
        String invoice = "in_renewal" + suffix;
        var now = Instant.parse("2026-03-01T10:00:00Z");
        var service = new RecurringInvoiceStripe.ServicePeriod(now, Instant.parse("2026-04-01T10:00:00Z"));
        var failed = new RecurringInvoiceStripe.InvoiceObservation(invoice, "open", "subscription_cycle", "pln",
                500, 0, 500, "FAILED", service, now, null, now.plusSeconds(3600), null, null, false);
        when(invoices.read(any(), eq(invoice), any())).thenReturn(failed);
        webhook(invoiceEvent("evt_failed" + suffix, id, invoice, providerSubscription, "invoice.payment_failed"))
                .andExpect(status().isNoContent());
        assertThat(jdbc.sql("select payment_state from stripe_invoices where stripe_invoice_id = ?")
                .param(invoice).query(String.class).single()).isEqualTo("FAILED");
        assertThat(jdbc.sql("select count(*) from stripe_paid_periods where subscription_id = ?")
                .param(membershipId).query(Long.class).single()).isZero();
        var proof = new InitialPaymentStripe.VerifiedPayment(new PaymentEvidence.Payment(invoice, "inpay_renewal" + suffix,
                "pi_renewal" + suffix, "ch_renewal" + suffix, "tr_renewal" + suffix, "fee_renewal" + suffix, 50L, now), FinancialValidity.VALID);
        var paid = new RecurringInvoiceStripe.InvoiceObservation(invoice, "paid", "subscription_cycle", "pln",
                500, 500, 0, "PAID", service, now, now, null, proof, null, false);
        when(invoices.read(any(), eq(invoice), eq("invoice.paid"))).thenReturn(paid);
        var samePaymentWithLaterProviderTime = new InitialPaymentStripe.VerifiedPayment(new PaymentEvidence.Payment(invoice,
                proof.payment().invoicePaymentId(), proof.payment().intentId(), proof.payment().chargeId(),
                proof.payment().transferId(), proof.payment().applicationFeeId(), 50L, now.plusSeconds(3600)), FinancialValidity.VALID);
        var reread = new RecurringInvoiceStripe.InvoiceObservation(invoice, "paid", "subscription_cycle", "pln",
                500, 500, 0, "PAID", service, now, now, null, samePaymentWithLaterProviderTime, null, false);
        when(invoices.read(any(), eq(invoice), eq("invoice.payment_succeeded"))).thenReturn(reread);
        webhook(invoiceEvent("evt_renewed" + suffix, id, invoice, providerSubscription, "invoice.paid"))
                .andExpect(status().isNoContent());
        webhook(invoiceEvent("evt_repeat" + suffix, id, invoice, providerSubscription, "invoice.payment_succeeded"))
                .andExpect(status().isNoContent());
        webhook(invoiceEvent("evt_stale_failure" + suffix, id, invoice, providerSubscription, "invoice.payment_failed"))
                .andExpect(status().isNoContent());
        var conflictingCharge = new InitialPaymentStripe.VerifiedPayment(new PaymentEvidence.Payment(invoice,
                proof.payment().invoicePaymentId(), proof.payment().intentId(), "ch_other" + suffix,
                proof.payment().transferId(), proof.payment().applicationFeeId(), 50L, now), FinancialValidity.VALID);
        when(invoices.read(any(), eq(invoice), eq("invoice.finalized"))).thenReturn(
                new RecurringInvoiceStripe.InvoiceObservation(invoice, "paid", "subscription_cycle", "pln",
                        500, 500, 0, "PAID", service, now, now, null, conflictingCharge, null, false));
        webhook(invoiceEvent("evt_conflicting_charge" + suffix, id, invoice, providerSubscription, "invoice.finalized"))
                .andExpect(status().isServiceUnavailable());
        assertThat(jdbc.sql("select payment_state from stripe_invoices where stripe_invoice_id = ?")
                .param(invoice).query(String.class).single()).isEqualTo("PAID");
        assertThat(jdbc.sql("select count(*) from stripe_paid_periods where subscription_id = ?")
                .param(membershipId).query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select extract(epoch from paid_at)::bigint from stripe_recurring_payments where stripe_invoice_payment_id = ?")
                .param(proof.payment().invoicePaymentId()).query(Long.class).single()).isEqualTo(now.getEpochSecond());
        mvc.perform(get("/api/v1/users/me/payments").header(AUTHORIZATION, bearer(fixture.buyer())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(2));
        var paymentId = jdbc.sql("select id from stripe_recurring_payments where stripe_invoice_payment_id = ?")
                .param(proof.payment().invoicePaymentId()).query(UUID.class).single();
        mvc.perform(get("/api/v1/users/me/payments/" + paymentId).header(AUTHORIZATION, bearer(fixture.stranger())))
                .andExpect(status().isNotFound());
    }

    @Test
    void recoversDeferredInvoiceAfterAnInterruptedProcessingLease() throws Exception {
        Fixture fixture = fixture();
        UUID id = start(fixture);
        String suffix = compact(id);
        String subscription = "sub_lease" + suffix;
        var initial = new PaymentEvidence(sessionId(id), "PAYMENT_CONFIRMED", Instant.now().plusSeconds(3600),
                new PaymentEvidence.Subscription(subscription, "active"),
                new PaymentEvidence.Payment("in_lease" + suffix, "inpay_lease" + suffix, "pi_lease" + suffix,
                        "ch_lease" + suffix, null, null, null, Instant.now()));
        when(payments.read(any(), eq(sessionId(id)), isNull())).thenReturn(Optional.of(initial));
        webhook(event("evt_lease_initial" + suffix, id, "checkout.session.completed", false)).andExpect(status().isNoContent());
        String invoice = "in_lease_renewal" + suffix;
        String event = "evt_deferred" + suffix;
        jdbc.sql("""
                INSERT INTO stripe_platform_webhook_events(id, environment, platform_account_id, stripe_event_id,
                    event_type, stripe_object_id, checkout_hint, subscription_hint, initial_invoice, status, attempts,
                    received_at, last_attempt_at, processed_at, claim_id, claim_until)
                VALUES (?, 'sandbox', ?, ?, 'invoice.payment_failed', ?, ?, ?, false, 'DEFERRED', 1,
                    now() - interval '20 minutes', now() - interval '10 minutes', now() - interval '10 minutes',
                    gen_random_uuid(), now() - interval '5 minutes')
                """).params(UUID.randomUUID(), PLATFORM, event, invoice, id, subscription).update();
        var observation = new RecurringInvoiceStripe.InvoiceObservation(invoice, "open", "subscription_cycle", "pln",
                500, 0, 500, "FAILED", null, Instant.now(), null, null, null, null, false);
        when(invoices.read(any(), eq(invoice), eq("invoice.payment_failed"))).thenReturn(observation);
        inbox.recover(PLATFORM, 10);
        assertThat(jdbc.sql("""
                        select status || ':' || attempts || ':' || (claim_until is null)::text
                        from stripe_platform_webhook_events where stripe_event_id = ?
                        """).param(event).query(String.class).single()).isEqualTo("PROCESSED:2:true");
        assertThat(jdbc.sql("select payment_state from stripe_invoices where stripe_invoice_id = ?")
                .param(invoice).query(String.class).single()).isEqualTo("FAILED");
    }

    @Test
    void checksExactPaidBoundariesScopeOriginalTierAndCurrentAccount() throws Exception {
        Coverage coverage = paidCoverage();
        var fixture = coverage.fixture();
        var eligible = Map.of(coverage.creator(), Set.of(coverage.tier()));
        assertThat(entitlements.qualifyingTiers(fixture.buyer().id(), List.of(coverage.creator()), coverage.start().minusMillis(1))).isEmpty();
        assertThat(entitlements.qualifyingTiers(fixture.buyer().id(), List.of(coverage.creator()), coverage.start())).isEqualTo(eligible);
        assertThat(entitlements.qualifyingTiers(fixture.buyer().id(), List.of(coverage.creator()), coverage.end().minusMillis(1))).isEqualTo(eligible);
        assertThat(entitlements.qualifyingTiers(fixture.buyer().id(), List.of(coverage.creator()), coverage.end())).isEmpty();
        assertThat(entitlements.qualifyingTiers(fixture.stranger().id(), List.of(coverage.creator()), coverage.start())).isEmpty();
        assertThat(entitlements.qualifyingTiers(fixture.buyer().id(), List.of(UUID.randomUUID()), coverage.start())).isEmpty();

        jdbc.sql("update membership_tiers set status='ARCHIVED', archived_at=now() where id=?").param(coverage.tier()).update();
        jdbc.sql("update tier_prices set retired_at=now() where id=?").param(fixture.price()).update();
        assertThat(entitlements.qualifyingTiers(fixture.buyer().id(), List.of(coverage.creator()), coverage.start())).isEqualTo(eligible);

        Instant cancel = coverage.start().plusSeconds(120);
        jdbc.sql("update stripe_subscriptions set provider_status='past_due', cancel_at_period_end=true, cancel_at=? where checkout_id=?")
                .params(cancel.atOffset(ZoneOffset.UTC), coverage.checkout()).update();
        assertThat(entitlements.qualifyingTiers(fixture.buyer().id(), List.of(coverage.creator()), cancel.minusMillis(1))).isEqualTo(eligible);
        assertThat(entitlements.qualifyingTiers(fixture.buyer().id(), List.of(coverage.creator()), cancel)).isEmpty();

        jdbc.sql("update users set status='SUSPENDED', suspended_until=? where id=?")
                .params(coverage.start().plusSeconds(30).atOffset(ZoneOffset.UTC), fixture.buyer().id()).update();
        assertThat(entitlements.qualifyingTiers(fixture.buyer().id(), List.of(coverage.creator()), coverage.start())).isEmpty();
        assertThat(entitlements.qualifyingTiers(fixture.buyer().id(), List.of(coverage.creator()), coverage.start().plusSeconds(30))).isEqualTo(eligible);

        jdbc.sql("update stripe_subscriptions set reconciliation_status='MISMATCH' where checkout_id=?").param(coverage.checkout()).update();
        assertThat(entitlements.qualifyingTiers(fixture.buyer().id(), List.of(coverage.creator()), cancel.minusMillis(1))).isEmpty();
    }

    @Test
    void deniesOldUnknownAndSimulatedFinancialEvidence() throws Exception {
        Coverage coverage = paidCoverage();
        jdbc.sql("update stripe_invoices set provider_test_clock=true where stripe_invoice_id=?").param(coverage.payment().invoiceId()).update();
        assertThat(entitlements.qualifyingTiers(coverage.fixture().buyer().id(), List.of(coverage.creator()), coverage.start())).isEmpty();
        jdbc.sql("update stripe_invoices set provider_test_clock=false, financial_validity='UNKNOWN' where stripe_invoice_id=?")
                .param(coverage.payment().invoiceId()).update();
        assertThat(entitlements.qualifyingTiers(coverage.fixture().buyer().id(), List.of(coverage.creator()), coverage.start())).isEmpty();
        jdbc.sql("update stripe_invoices set financial_validity='VALID', financial_verified_at=? where stripe_invoice_id=?")
                .params(coverage.start().minusSeconds(3600).atOffset(ZoneOffset.UTC), coverage.payment().invoiceId()).update();
        assertThat(entitlements.qualifyingTiers(coverage.fixture().buyer().id(), List.of(coverage.creator()), coverage.start())).isEmpty();
    }

    @Test
    void engagementUsesCurrentVerifiedPaidPeriodAndPermitsPrivateRemovalAfterLossOfAccess() throws Exception {
        Coverage coverage = paidCoverage(Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(30));
        Fixture fixture = coverage.fixture();
        UUID postId = discussionPost(coverage.creator(), "member-discussion", "SELECTED_TIERS");
        jdbc.sql("insert into post_tiers(post_id, creator_id, tier_id) values (?, ?, ?)")
                .params(postId, coverage.creator(), coverage.tier()).update();
        UUID foreignCreator = jdbc.sql("select id from creator_profiles where user_id = ?")
                .param(fixture().creator().id()).query(UUID.class).single();
        UUID foreign = discussionPost(foreignCreator, "foreign-discussion", "MEMBERS_ONLY");
        UUID wrongTier = jdbc.sql("""
                insert into membership_tiers(creator_id,name,description,sort_order)
                values (?, 'Different tier', 'An unrelated tier', 1) returning id
                """).param(coverage.creator()).query(UUID.class).single();
        UUID wrongTierPost = discussionPost(coverage.creator(), "different-tier-discussion", "SELECTED_TIERS");
        jdbc.sql("insert into post_tiers(post_id, creator_id, tier_id) values (?, ?, ?)")
                .params(wrongTierPost, coverage.creator(), wrongTier).update();

        String path = "/api/v1/posts/" + postId;
        UUID comment = UUID.randomUUID();
        write(fixture.buyer(), path + "/comments", Map.of("id", comment, "body", "Protected discussion fixture"))
                .andExpect(status().isCreated());
        mutate(fixture.buyer(), put(path + "/like")).andExpect(status().isNoContent());
        mutate(fixture.buyer(), put(path + "/bookmark")).andExpect(status().isNoContent());
        mvc.perform(get(path + "/comments").header(AUTHORIZATION, bearer(fixture.buyer())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].body").value("Protected discussion fixture"));
        mvc.perform(get(path + "/comments")).andExpect(status().isNotFound());
        mvc.perform(get(path + "/comments").header(AUTHORIZATION, bearer(fixture.stranger()))).andExpect(status().isNotFound());
        for (UUID denied : List.of(foreign, wrongTierPost)) {
            mvc.perform(get("/api/v1/posts/" + denied + "/comments").header(AUTHORIZATION, bearer(fixture.buyer())))
                    .andExpect(status().isNotFound());
        }

        jdbc.sql("update stripe_invoices set provider_test_clock = true where stripe_invoice_id = ?")
                .param(coverage.payment().invoiceId()).update();
        mvc.perform(get(path + "/comments").header(AUTHORIZATION, bearer(fixture.buyer()))).andExpect(status().isNotFound());
        jdbc.sql("update stripe_invoices set provider_test_clock = false, financial_validity = 'DISPUTED' where stripe_invoice_id = ?")
                .param(coverage.payment().invoiceId()).update();
        mvc.perform(get(path + "/comments").header(AUTHORIZATION, bearer(fixture.buyer()))).andExpect(status().isNotFound());
        jdbc.sql("update stripe_invoices set financial_validity = 'VALID' where stripe_invoice_id = ?")
                .param(coverage.payment().invoiceId()).update();
        mvc.perform(get(path + "/comments").header(AUTHORIZATION, bearer(fixture.buyer()))).andExpect(status().isOk());

        jdbc.sql("update stripe_subscriptions set cancel_at_period_end = true, cancel_at = now() - interval '1 second' where checkout_id = ?")
                .param(coverage.checkout()).update();
        mvc.perform(get(path + "/comments").header(AUTHORIZATION, bearer(fixture.buyer()))).andExpect(status().isNotFound());
        write(fixture.buyer(), path + "/comments", Map.of("id", UUID.randomUUID(), "body", "Expired access"))
                .andExpect(status().isNotFound());
        mutate(fixture.buyer(), put(path + "/like")).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/users/me/bookmarks").header(AUTHORIZATION, bearer(fixture.buyer())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].post.fullAccess").value(false));
        mutate(fixture.buyer(), delete(path + "/like")).andExpect(status().isNoContent());
        mutate(fixture.buyer(), delete("/api/v1/comments/" + comment)).andExpect(status().isNoContent());
    }

    private UUID discussionPost(UUID creator, String slug, String audience) {
        return jdbc.sql("""
                insert into posts(creator_id, slug, title, teaser, content, status, audience, first_published_at, published_at)
                values (?, ?, 'Protected discussion', 'Public discussion preview',
                    '[{"type":"paragraph","spans":[{"text":"Synthetic content"}]}]'::jsonb,
                    'PUBLISHED', ?, now(), now()) returning id
                """).params(creator, slug, audience).query(UUID.class).single();
    }

    @Test
    void leavesUnpaidGapsAndDeniesAnInvoiceWithConflictingPaymentRows() throws Exception {
        Coverage coverage = paidCoverage();
        String suffix = compact(coverage.checkout());
        String subscription = "sub_" + suffix;
        String invoice = "in_next" + suffix;
        UUID viewer = coverage.fixture().buyer().id();
        var creators = List.of(coverage.creator());
        Instant nextStart = coverage.end().plusSeconds(120);
        Instant nextEnd = nextStart.plusSeconds(600);
        var period = new RecurringInvoiceStripe.ServicePeriod(nextStart, nextEnd);
        when(invoices.read(any(), eq(invoice), eq("invoice.payment_failed"))).thenReturn(
                new RecurringInvoiceStripe.InvoiceObservation(invoice, "open", "subscription_cycle", "pln", 500, 0, 500,
                        "FAILED", period, nextStart, null, null, null, null, false));
        webhook(invoiceEvent("evt_gap_failed" + suffix, coverage.checkout(), invoice, subscription, "invoice.payment_failed"))
                .andExpect(status().isNoContent());
        assertThat(entitlements.qualifyingTiers(viewer, creators, nextStart)).isEmpty();

        var payment = new PaymentEvidence.Payment(invoice, "inpay_next" + suffix, "pi_next" + suffix, "ch_next" + suffix,
                "tr_next" + suffix, "fee_next" + suffix, 50L, nextStart);
        when(invoices.read(any(), eq(invoice), eq("invoice.paid"))).thenReturn(
                new RecurringInvoiceStripe.InvoiceObservation(invoice, "paid", "subscription_cycle", "pln", 500, 500, 0,
                        "PAID", period, nextStart, nextStart, null,
                        new InitialPaymentStripe.VerifiedPayment(payment, FinancialValidity.VALID), null, false));
        webhook(invoiceEvent("evt_gap_recovered" + suffix, coverage.checkout(), invoice, subscription, "invoice.paid"))
                .andExpect(status().isNoContent());
        assertThat(entitlements.qualifyingTiers(viewer, creators, coverage.end())).isEmpty();
        assertThat(entitlements.qualifyingTiers(viewer, creators, nextStart)).containsEntry(coverage.creator(), Set.of(coverage.tier()));

        jdbc.sql("""
                insert into stripe_recurring_payments(id, invoice_id, environment, platform_account_id, stripe_invoice_payment_id,
                    stripe_payment_intent_id, stripe_charge_id, amount_minor, currency, paid_at, created_at)
                select gen_random_uuid(), invoice_id, environment, platform_account_id, ?, ?, ?, amount_minor, currency, paid_at, created_at
                from stripe_recurring_payments where stripe_invoice_payment_id=?
                """).params("inpay_conflict" + suffix, "pi_conflict" + suffix, "ch_conflict" + suffix, payment.invoicePaymentId()).update();
        assertThat(entitlements.qualifyingTiers(viewer, creators, nextStart)).isEmpty();
    }

    @Test
    void adjacentAndOverlappingVerifiedPeriodsKeepOneQualifyingTier() throws Exception {
        Coverage coverage = paidCoverage();
        Instant nextEnd = coverage.end().plusSeconds(120);
        Instant overlapStart = coverage.end().plusSeconds(60);
        Instant overlapEnd = nextEnd.plusSeconds(60);
        record Renewal(String label, Instant start, Instant end) {}
        for (var renewal : List.of(new Renewal("adjacent", coverage.end(), nextEnd),
                new Renewal("overlap", overlapStart, overlapEnd))) {
            String suffix = renewal.label() + compact(coverage.checkout());
            String invoice = "in_" + suffix;
            var payment = new PaymentEvidence.Payment(invoice, "inpay_" + suffix, "pi_" + suffix, "ch_" + suffix,
                    "tr_" + suffix, "fee_" + suffix, 50L, renewal.start());
            var period = new RecurringInvoiceStripe.ServicePeriod(renewal.start(), renewal.end());
            when(invoices.read(any(), eq(invoice), eq("invoice.paid"))).thenReturn(
                    new RecurringInvoiceStripe.InvoiceObservation(invoice, "paid", "subscription_cycle", "pln", 500, 500, 0,
                            "PAID", period, renewal.start(), renewal.start(), null,
                            new InitialPaymentStripe.VerifiedPayment(payment, FinancialValidity.VALID), null, false));
            webhook(invoiceEvent("evt_" + suffix, coverage.checkout(), invoice, "sub_" + compact(coverage.checkout()), "invoice.paid"))
                    .andExpect(status().isNoContent());
        }
        UUID viewer = coverage.fixture().buyer().id();
        var creators = List.of(coverage.creator());
        var eligible = Map.of(coverage.creator(), Set.of(coverage.tier()));
        assertThat(entitlements.qualifyingTiers(viewer, creators, coverage.end())).isEqualTo(eligible);
        assertThat(entitlements.qualifyingTiers(viewer, creators, overlapStart)).isEqualTo(eligible);
        assertThat(entitlements.qualifyingTiers(viewer, creators, nextEnd)).isEqualTo(eligible);
        assertThat(entitlements.qualifyingTiers(viewer, creators, overlapEnd)).isEmpty();
    }

    @Test
    void rechecksSignedAdjustmentsWithoutDeletingPaymentOrCoverage() throws Exception {
        Coverage coverage = paidCoverage();
        String suffix = compact(coverage.checkout());
        String invoice = coverage.payment().invoiceId();
        when(invoices.read(any(), eq(invoice), eq("charge.dispute.created")))
                .thenThrow(PaymentProblems.unavailable()).thenReturn(coveredInvoice(coverage, FinancialValidity.DISPUTED));
        String open = adjustment("evt_open" + suffix, "charge.dispute.created", "dispute", "dp_" + suffix, coverage.payment().chargeId());
        webhook(open).andExpect(status().isServiceUnavailable());
        assertThat(entitlements.qualifyingTiers(coverage.fixture().buyer().id(), List.of(coverage.creator()), coverage.start())).isEmpty();
        webhook(open).andExpect(status().isNoContent());
        assertThat(entitlements.qualifyingTiers(coverage.fixture().buyer().id(), List.of(coverage.creator()), coverage.start())).isEmpty();

        when(invoices.read(any(), eq(invoice), eq("charge.dispute.closed"))).thenReturn(coveredInvoice(coverage, FinancialValidity.VALID));
        webhook(adjustment("evt_won" + suffix, "charge.dispute.closed", "dispute", "dp_" + suffix, coverage.payment().chargeId()))
                .andExpect(status().isNoContent());
        assertThat(entitlements.qualifyingTiers(coverage.fixture().buyer().id(), List.of(coverage.creator()), coverage.start()))
                .containsEntry(coverage.creator(), Set.of(coverage.tier()));

        when(invoices.read(any(), eq(invoice), eq("charge.refunded")))
                .thenReturn(coveredInvoice(coverage, FinancialValidity.PARTIALLY_REFUNDED), coveredInvoice(coverage, FinancialValidity.REFUNDED));
        webhook(adjustment("evt_partial" + suffix, "charge.refunded", "charge", coverage.payment().chargeId(), null))
                .andExpect(status().isNoContent());
        assertThat(entitlements.qualifyingTiers(coverage.fixture().buyer().id(), List.of(coverage.creator()), coverage.start()))
                .containsEntry(coverage.creator(), Set.of(coverage.tier()));
        webhook(adjustment("evt_refunded" + suffix, "charge.refunded", "charge", coverage.payment().chargeId(), null))
                .andExpect(status().isNoContent());
        assertThat(entitlements.qualifyingTiers(coverage.fixture().buyer().id(), List.of(coverage.creator()), coverage.start())).isEmpty();

        when(invoices.read(any(), eq(invoice), eq("transfer.reversed"))).thenReturn(coveredInvoice(coverage, FinancialValidity.REVERSED));
        webhook(adjustment("evt_reversed" + suffix, "transfer.reversed", "transfer", coverage.payment().transferId(), null))
                .andExpect(status().isNoContent());
        assertThat(entitlements.qualifyingTiers(coverage.fixture().buyer().id(), List.of(coverage.creator()), coverage.start())).isEmpty();
        assertThat(jdbc.sql("select count(*) from stripe_paid_periods p join stripe_invoices i on i.id=p.invoice_id where i.stripe_invoice_id=?")
                .param(invoice).query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from stripe_initial_payments where stripe_invoice_id=?")
                .param(invoice).query(Long.class).single()).isEqualTo(1);
    }

    private Coverage paidCoverage() throws Exception {
        return paidCoverage(Instant.now().truncatedTo(ChronoUnit.SECONDS).plusSeconds(30));
    }

    private Coverage paidCoverage(Instant start) throws Exception {
        return paidCoverage(start, fixture(), "pln", 500);
    }

    private Coverage paidCoverage(Instant start, Fixture fixture, String currency, long amount) throws Exception {
        doAnswer(call -> {
            SessionRequest request = call.getArgument(0);
            String id = sessionId(request.checkoutId());
            return new Session(id, false, "subscription", "open", "unpaid", request.customer(), request.checkoutId().toString(),
                    request.checkoutId().toString(), amount, currency, request.expiresAt(),
                    "https://checkout.stripe.com/g/pay/" + id + "#fixture", request.price(), 1L);
        }).when(checkout).createSession(any());
        UUID checkoutId = start(fixture, amount);
        String suffix = compact(checkoutId);
        String provider = "sub_" + suffix;
        Instant end = start.plusSeconds(600);
        var payment = new PaymentEvidence.Payment("in_" + suffix, "inpay_" + suffix, "pi_" + suffix,
                "ch_" + suffix, "tr_" + suffix, "fee_" + suffix, 50L, start.minusSeconds(60));
        var firstPayment = new PaymentEvidence.Payment(payment.invoiceId(), payment.invoicePaymentId(), payment.intentId(),
                payment.chargeId(), null, payment.applicationFeeId(), payment.applicationFeeMinor(), payment.paidAt());
        when(payments.read(any(), eq(sessionId(checkoutId)), isNull())).thenReturn(Optional.of(new PaymentEvidence(
                sessionId(checkoutId), "PAYMENT_CONFIRMED", end, new PaymentEvidence.Subscription(provider, "active"), firstPayment)));
        webhook(event("evt_initial" + suffix, checkoutId, "checkout.session.completed", false)).andExpect(status().isNoContent());
        UUID creator = jdbc.sql("select creator_id from checkout_sessions where id=?").param(checkoutId).query(UUID.class).single();
        UUID tier = jdbc.sql("select tier_id from checkout_sessions where id=?").param(checkoutId).query(UUID.class).single();
        assertThat(entitlements.qualifyingTiers(fixture.buyer().id(), List.of(creator), start)).isEmpty();
        jdbc.sql("""
                update stripe_subscriptions set stripe_subscription_item_id=?, lifecycle_synced_at=?, reconciliation_status='SYNCED',
                    billing_period_start=?, billing_period_end=?, latest_invoice_id=? where checkout_id=?
                """).params("si_" + suffix, start.minusSeconds(60).atOffset(ZoneOffset.UTC), start.atOffset(ZoneOffset.UTC),
                end.atOffset(ZoneOffset.UTC), payment.invoiceId(), checkoutId).update();
        var coverage = new Coverage(fixture, checkoutId, creator, tier, start, end, payment);
        when(invoices.read(any(), eq(payment.invoiceId()), eq("invoice.paid")))
                .thenReturn(coveredInvoice(coverage, FinancialValidity.VALID, currency, amount));
        webhook(invoiceEvent("evt_paid" + suffix, checkoutId, payment.invoiceId(), provider, "invoice.paid")).andExpect(status().isNoContent());
        assertThat(jdbc.sql("select stripe_transfer_id from stripe_initial_payments where stripe_invoice_id=?")
                .param(payment.invoiceId()).query(String.class).single()).isEqualTo(payment.transferId());
        return coverage;
    }

    private static RecurringInvoiceStripe.InvoiceObservation coveredInvoice(Coverage coverage, FinancialValidity validity) {
        return coveredInvoice(coverage, validity, "pln", 500);
    }

    private static RecurringInvoiceStripe.InvoiceObservation coveredInvoice(Coverage coverage, FinancialValidity validity,
                                                                           String currency, long amount) {
        var payment = coverage.payment();
        return new RecurringInvoiceStripe.InvoiceObservation(payment.invoiceId(), "paid", "subscription_create", currency, amount,
                amount, 0, "PAID", new RecurringInvoiceStripe.ServicePeriod(coverage.start(), coverage.end()), payment.paidAt(),
                payment.paidAt(), null, new InitialPaymentStripe.VerifiedPayment(payment, validity), null, false);
    }

    private String adjustment(String id, String type, String object, String objectId, String charge) {
        var payload = charge == null ? Map.of("id", objectId, "object", object) : Map.of("id", objectId, "object", object, "charge", charge);
        return json.writeValueAsString(Map.of("object", "event", "id", id, "livemode", false, "type", type,
                "created", Instant.now().getEpochSecond(), "data", Map.of("object", payload)));
    }

    private String invoiceEvent(String id, UUID checkout, String invoice, String subscription, String type) {
        return json.writeValueAsString(Map.of("object", "event", "id", id, "livemode", false,
                "type", type, "created", Instant.now().getEpochSecond(), "data", Map.of("object", Map.of(
                        "object", "invoice", "id", invoice, "billing_reason", "subscription_cycle",
                        "parent", Map.of("subscription_details", Map.of("subscription", subscription,
                                "metadata", Map.of("creatorhub_checkout_id", checkout.toString())))))));
    }

    private UUID start(Fixture fixture) throws Exception {
        return start(fixture, 500);
    }

    private UUID start(Fixture fixture, long amount) throws Exception {
        var response = write(fixture.buyer(), CHECKOUT, Map.of("tierPriceId", fixture.price()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("OPEN"))
                .andExpect(jsonPath("$.amountMinor").value(amount)).andReturn().getResponse();
        return UUID.fromString(json.readTree(response.getContentAsByteArray()).path("id").stringValue());
    }

    private ResultActions read(Fixture fixture, UUID id) throws Exception {
        return mvc.perform(get(CHECKOUT + "/" + id).header(AUTHORIZATION, bearer(fixture.buyer())));
    }

    private ResultActions write(Identity actor, String path, Map<String, ?> body) throws Exception {
        var csrf = mvc.perform(get("/api/v1/auth/csrf")).andExpect(status().isOk()).andReturn().getResponse();
        String cookie = csrf.getHeader(SET_COOKIE).split(";", 2)[0].split("=", 2)[1];
        return mvc.perform(post(path).header(AUTHORIZATION, bearer(actor)).header(ORIGIN, "http://127.0.0.1:3000")
                .cookie(new Cookie("CH-API-XSRF", cookie)).header("X-XSRF-TOKEN", json.readTree(csrf.getContentAsByteArray()).path("token").stringValue())
                .contentType(APPLICATION_JSON).content(json.writeValueAsBytes(body)));
    }

    private ResultActions mutate(Identity actor, MockHttpServletRequestBuilder request) throws Exception {
        var csrf = mvc.perform(get("/api/v1/auth/csrf")).andExpect(status().isOk()).andReturn().getResponse();
        String cookie = csrf.getHeader(SET_COOKIE).split(";", 2)[0].split("=", 2)[1];
        return mvc.perform(request.header(AUTHORIZATION, bearer(actor)).header(ORIGIN, "http://127.0.0.1:3000")
                .cookie(new Cookie("CH-API-XSRF", cookie))
                .header("X-XSRF-TOKEN", json.readTree(csrf.getContentAsByteArray()).path("token").stringValue()));
    }

    private ResultActions webhook(String body) throws Exception {
        long time = Instant.now().getEpochSecond();
        var signer = Mac.getInstance("HmacSHA256");
        signer.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String digest = HexFormat.of().formatHex(signer.doFinal((time + "." + body).getBytes(StandardCharsets.UTF_8)));
        return mvc.perform(post(WEBHOOK).contentType(APPLICATION_JSON).content(body).header("Stripe-Signature", "t=" + time + ",v1=" + digest));
    }

    private String event(String id, UUID checkoutId, String eventType, boolean live) {
        return json.writeValueAsString(Map.of("object", "event", "id", id, "livemode", live,
                "type", eventType, "created", Instant.now().getEpochSecond(), "data", Map.of("object", Map.of(
                        "object", "checkout.session", "id", sessionId(checkoutId), "payment_status", "paid",
                        "client_reference_id", checkoutId.toString(),
                        "metadata", Map.of("creatorhub_checkout_id", checkoutId.toString())))));
    }

    private Fixture fixture() {
        return fixture("PLN", 500);
    }

    private Fixture fixture(String currency, long amount) {
        Identity buyer = identity("buyer", false);
        Identity stranger = identity("stranger", false);
        Identity creator = identity("owner", true);
        UUID profile = UUID.randomUUID();
        UUID tier = UUID.randomUUID();
        UUID price = UUID.randomUUID();
        String destination = "acct_" + compact(profile);
        jdbc.sql("""
                insert into creator_profiles(id,user_id,slug,display_name,tagline,about,publication_status,
                    onboarding_rules_version,onboarding_accepted_at,published_at)
                values (?, ?, ?, 'Sandbox Creator', 'Sandbox', 'Sandbox creator test.', 'PUBLISHED', 'creator-guidelines-v1', now(), now())
                """).params(profile, creator.id(), "checkout-" + compact(profile).substring(0, 12)).update();
        jdbc.sql("insert into creator_membership_settings(creator_id,currency) values (?, ?)").params(profile, currency).update();
        jdbc.sql("insert into membership_tiers(id,creator_id,name,description,sort_order) values (?, ?, 'Studio tier', 'A test tier', 0)")
                .params(tier, profile).update();
        jdbc.sql("""
                insert into tier_prices(id,tier_id,creator_id,billing_interval,amount_minor,currency,version_number)
                values (?, ?, ?, 'MONTHLY', ?, ?, 1)
                """).params(price, tier, profile, amount, currency).update();
        jdbc.sql("update membership_tiers set status='PUBLISHED', first_published_at=now() where id=?").param(tier).update();
        jdbc.sql("""
                insert into creator_stripe_accounts(id,creator_id,environment,platform_account_id,stripe_account_id,country,status,
                    card_payments_active,transfers_active,charges_enabled,payouts_enabled,details_submitted,last_synced_at,created_at,updated_at)
                values (gen_random_uuid(), ?, 'sandbox', ?, ?, 'PL', 'READY', true, true, true, true, true, now(), now(), now())
                """).params(profile, PLATFORM, destination).update();
        when(connect.retrieve(destination)).thenReturn(Optional.of(new StripeConnectGateway.Account(destination, "PL", true,
                true, true, true, true, 0, 0, 0, false)));
        return new Fixture(buyer, stranger, creator, price, destination);
    }

    private Identity identity(String prefix, boolean creator) {
        UUID user = UUID.randomUUID();
        UUID session = UUID.randomUUID();
        String name = prefix + "_" + compact(user).substring(0, 12);
        jdbc.sql("insert into users(id, email, username, password_hash, status) values(?, ?, ?, ?, 'ACTIVE')")
                .params(user, name + "@example.test", name, passwordEncoder.encode(UUID.randomUUID().toString())).update();
        jdbc.sql("insert into user_roles(user_id,role_id) select ?,id from roles where name in ('USER', ?)")
                .params(user, creator ? "CREATOR" : "USER").update();
        Instant now = Instant.now();
        jdbc.sql("insert into auth_sessions(id,user_id,family_id,created_at,expires_at,last_activity_at) values(?,?,?,?,?,?)")
                .params(session, user, session, now.atOffset(ZoneOffset.UTC), now.plusSeconds(3600).atOffset(ZoneOffset.UTC), now.atOffset(ZoneOffset.UTC)).update();
        return new Identity(user, tokens.issue(user, session, Set.of(GlobalRole.USER), now));
    }

    private String priceBody(UUID price) { return json.writeValueAsString(Map.of("tierPriceId", price)); }
    private static String bearer(Identity identity) { return "Bearer " + identity.token(); }
    private static String sessionId(UUID checkout) { return "cs_test_" + compact(checkout); }
    private static String compact(UUID id) { return id.toString().replace("-", ""); }
    private record Identity(UUID id, String token) { }
    private record Fixture(Identity buyer, Identity stranger, Identity creator, UUID price, String destination) { }
    private record Coverage(Fixture fixture, UUID checkout, UUID creator, UUID tier, Instant start, Instant end,
                            PaymentEvidence.Payment payment) { }
}
