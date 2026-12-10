package com.creatorhub.billing.payment;

import com.creatorhub.auth.security.AccessTokens;
import com.creatorhub.billing.checkout.StripeCheckoutGateway;
import com.creatorhub.billing.checkout.StripeCheckoutGateway.Session;
import com.creatorhub.billing.checkout.StripeCheckoutGateway.SessionRequest;
import com.creatorhub.billing.connect.StripeConnectGateway;
import com.creatorhub.billing.subscription.SubscriptionLifecycle;
import com.creatorhub.user.GlobalRole;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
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
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.HttpHeaders.ORIGIN;
import static org.springframework.http.HttpHeaders.SET_COOKIE;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
        verify(checkout, times(1)).createSession(any());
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
                500, 0, 500, "FAILED", service, now, null, now.plusSeconds(3600), null, null);
        when(invoices.read(any(), eq(invoice), any())).thenReturn(failed);
        webhook(invoiceEvent("evt_failed" + suffix, id, invoice, providerSubscription, "invoice.payment_failed"))
                .andExpect(status().isNoContent());
        assertThat(jdbc.sql("select payment_state from stripe_invoices where stripe_invoice_id = ?")
                .param(invoice).query(String.class).single()).isEqualTo("FAILED");
        assertThat(jdbc.sql("select count(*) from stripe_paid_periods where subscription_id = ?")
                .param(membershipId).query(Long.class).single()).isZero();
        var proof = new InitialPaymentStripe.VerifiedPayment(new PaymentEvidence.Payment(invoice, "inpay_renewal" + suffix,
                "pi_renewal" + suffix, "ch_renewal" + suffix, "tr_renewal" + suffix, "fee_renewal" + suffix, 50L, now), true);
        var paid = new RecurringInvoiceStripe.InvoiceObservation(invoice, "paid", "subscription_cycle", "pln",
                500, 500, 0, "PAID", service, now, now, null, proof, null);
        when(invoices.read(any(), eq(invoice), eq("invoice.paid"))).thenReturn(paid);
        var samePaymentWithLaterProviderTime = new InitialPaymentStripe.VerifiedPayment(new PaymentEvidence.Payment(invoice,
                proof.payment().invoicePaymentId(), proof.payment().intentId(), proof.payment().chargeId(),
                proof.payment().transferId(), proof.payment().applicationFeeId(), 50L, now.plusSeconds(3600)), true);
        var reread = new RecurringInvoiceStripe.InvoiceObservation(invoice, "paid", "subscription_cycle", "pln",
                500, 500, 0, "PAID", service, now, now, null, samePaymentWithLaterProviderTime, null);
        when(invoices.read(any(), eq(invoice), eq("invoice.payment_succeeded"))).thenReturn(reread);
        webhook(invoiceEvent("evt_renewed" + suffix, id, invoice, providerSubscription, "invoice.paid"))
                .andExpect(status().isNoContent());
        webhook(invoiceEvent("evt_repeat" + suffix, id, invoice, providerSubscription, "invoice.payment_succeeded"))
                .andExpect(status().isNoContent());
        webhook(invoiceEvent("evt_stale_failure" + suffix, id, invoice, providerSubscription, "invoice.payment_failed"))
                .andExpect(status().isNoContent());
        var conflictingCharge = new InitialPaymentStripe.VerifiedPayment(new PaymentEvidence.Payment(invoice,
                proof.payment().invoicePaymentId(), proof.payment().intentId(), "ch_other" + suffix,
                proof.payment().transferId(), proof.payment().applicationFeeId(), 50L, now), true);
        when(invoices.read(any(), eq(invoice), eq("invoice.finalized"))).thenReturn(
                new RecurringInvoiceStripe.InvoiceObservation(invoice, "paid", "subscription_cycle", "pln",
                        500, 500, 0, "PAID", service, now, now, null, conflictingCharge, null));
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
                500, 0, 500, "FAILED", null, Instant.now(), null, null, null, null);
        when(invoices.read(any(), eq(invoice), eq("invoice.payment_failed"))).thenReturn(observation);
        inbox.recover(PLATFORM, 10);
        assertThat(jdbc.sql("""
                        select status || ':' || attempts || ':' || (claim_until is null)::text
                        from stripe_platform_webhook_events where stripe_event_id = ?
                        """).param(event).query(String.class).single()).isEqualTo("PROCESSED:2:true");
        assertThat(jdbc.sql("select payment_state from stripe_invoices where stripe_invoice_id = ?")
                .param(invoice).query(String.class).single()).isEqualTo("FAILED");
    }

    private String invoiceEvent(String id, UUID checkout, String invoice, String subscription, String type) {
        return json.writeValueAsString(Map.of("object", "event", "id", id, "livemode", false,
                "type", type, "created", Instant.now().getEpochSecond(), "data", Map.of("object", Map.of(
                        "object", "invoice", "id", invoice, "billing_reason", "subscription_cycle",
                        "parent", Map.of("subscription_details", Map.of("subscription", subscription,
                                "metadata", Map.of("creatorhub_checkout_id", checkout.toString())))))));
    }

    private UUID start(Fixture fixture) throws Exception {
        var response = write(fixture.buyer(), CHECKOUT, Map.of("tierPriceId", fixture.price()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("OPEN"))
                .andExpect(jsonPath("$.amountMinor").value(500)).andReturn().getResponse();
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
        jdbc.sql("insert into creator_membership_settings(creator_id,currency) values (?, 'PLN')").param(profile).update();
        jdbc.sql("insert into membership_tiers(id,creator_id,name,description,sort_order) values (?, ?, 'Studio tier', 'A test tier', 0)")
                .params(tier, profile).update();
        jdbc.sql("""
                insert into tier_prices(id,tier_id,creator_id,billing_interval,amount_minor,currency,version_number)
                values (?, ?, ?, 'MONTHLY', 500, 'PLN', 1)
                """).params(price, tier, profile).update();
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
}
