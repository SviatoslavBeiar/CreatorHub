package com.creatorhub.billing.subscription;

import com.creatorhub.shared.exception.ApiProblem;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "creatorhub.stripe.enabled=true", "creatorhub.stripe.mode=sandbox",
        "creatorhub.stripe.platform-account-id=acct_Lifecycle", "creatorhub.stripe.platform-country=PL",
        "creatorhub.stripe.supported-countries=PL", "creatorhub.stripe.checkout.enabled=true"
})
@ActiveProfiles("test")
@Testcontainers
class SubscriptionLifecycleIntegrationTest {
    private static final String PLATFORM = "acct_Lifecycle";
    private static final Instant START = Instant.parse("2026-02-01T10:00:00Z");
    private static final Instant END = Instant.parse("2026-03-01T10:00:00Z");

    @Container @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-bookworm");

    @DynamicPropertySource
    static void stripeSettings(DynamicPropertyRegistry registry) {
        registry.add("creatorhub.stripe.secret-key", () -> "sk_test_" + compact(UUID.randomUUID()));
        registry.add("creatorhub.stripe.connect-webhook-secret", () -> "whsec_" + compact(UUID.randomUUID()));
        registry.add("creatorhub.stripe.checkout.platform-webhook-secret", () -> "whsec_" + compact(UUID.randomUUID()));
    }

    @MockitoBean SubscriptionProvider stripe;
    @Autowired SubscriptionLifecycle lifecycle;
    @Autowired SubscriptionStore store;
    @Autowired JdbcClient jdbc;
    @Autowired PasswordEncoder passwords;

    @Test
    void schedulesAndResumesWithoutChangingOwnershipOrTheOriginalCheckout() {
        Fixture fixture = fixture();
        var active = state(fixture, "active", false, false);
        var scheduled = state(fixture, "active", true, false);
        when(stripe.read(any())).thenReturn(active, scheduled, scheduled, active);

        assertThatThrownBy(() -> lifecycle.schedule(UUID.randomUUID(), fixture.membership(), true))
                .isInstanceOf(ApiProblem.class).hasMessage("Membership was not found.");
        var cancelled = lifecycle.schedule(fixture.owner(), fixture.membership(), true);
        assertThat(cancelled.subscriptionStatus()).isEqualTo("active");
        assertThat(cancelled.cancelAtPeriodEnd()).isTrue();
        assertThat(cancelled.cancelAt()).isEqualTo(END);
        assertThat(cancelled.billingPeriodEnd()).isEqualTo(END);
        assertThat(cancelled.canResume()).isTrue();
        assertThat(cancelled.checkoutId()).isEqualTo(fixture.checkout());
        var resumed = lifecycle.schedule(fixture.owner(), fixture.membership(), false);
        assertThat(resumed.cancelAtPeriodEnd()).isFalse();
        assertThat(resumed.cancelAt()).isNull();
        assertThat(resumed.canCancel()).isTrue();

        assertThat(lifecycle.memberships(fixture.owner(), fixture.slug(), true, 0, 1).items()).containsExactly(resumed);
        assertThat(lifecycle.memberships(UUID.randomUUID(), fixture.slug(), true, 0, 1).items()).isEmpty();
        verify(stripe, times(1)).setCancellation(any(), eq(true), any());
        verify(stripe, times(1)).setCancellation(any(), eq(false), any());
        assertThat(jdbc.sql("select count(*) from stripe_subscription_operations where subscription_id=? and status='APPLIED'")
                .param(fixture.membership()).query(Long.class).single()).isEqualTo(2);
        assertThat(notificationKinds(fixture)).containsExactlyInAnyOrder("MEMBERSHIP_CANCELLATION_SCHEDULED", "MEMBERSHIP_RESUMED");
    }

    @Test
    void emitsOneTerminationForOrdinaryEvidenceAndNoneForAProviderTestClock() {
        Fixture ordinary = fixture();
        Fixture simulated = fixture();
        when(stripe.read(any())).thenAnswer(call -> {
            SubscriptionModels.Binding binding = call.getArgument(0);
            Fixture current = binding.id().equals(ordinary.membership()) ? ordinary : simulated;
            return state(current, "canceled", false, current == simulated);
        });

        lifecycle.reconcile(ordinary.membership());
        lifecycle.reconcile(ordinary.membership());
        lifecycle.reconcile(simulated.membership());

        assertThat(notificationKinds(ordinary)).containsExactly("MEMBERSHIP_ENDED");
        assertThat(notificationKinds(simulated)).isEmpty();
    }

    @Test
    void recoversAnAmbiguousMutationFromTheProviderWithoutRepeatingIt() {
        Fixture fixture = fixture();
        when(stripe.read(any())).thenReturn(state(fixture, "active", false), state(fixture, "active", true));
        doThrow(SubscriptionProblem.unavailable()).when(stripe).setCancellation(any(), eq(true), any());

        assertThatThrownBy(() -> lifecycle.schedule(fixture.owner(), fixture.membership(), true))
                .isInstanceOfSatisfying(ApiProblem.class, problem -> {
                    assertThat(problem.code()).isEqualTo("billing_membership_pending");
                    assertThat(problem.retryAfter()).isEqualTo(java.time.Duration.ofMinutes(1));
                });
        assertThatThrownBy(() -> lifecycle.schedule(fixture.owner(), fixture.membership(), false))
                .hasMessageContaining("already in progress");
        UUID operation = jdbc.sql("""
                update stripe_subscription_operations set lease_until=now()-interval '1 second'
                where subscription_id=? and status='PENDING' returning id
                """).param(fixture.membership()).query(UUID.class).single();
        lifecycle.recoverPending(operation);

        assertThat(lifecycle.membership(fixture.owner(), fixture.membership()).cancelAtPeriodEnd()).isTrue();
        verify(stripe, times(1)).setCancellation(any(), eq(true), eq(operation));
        assertThat(jdbc.sql("select status from stripe_subscription_operations where id=?").param(operation)
                .query(String.class).single()).isEqualTo("APPLIED");
    }

    @Test
    void olderObservationCannotReleasePurchaseAndAuthoritativeTerminalProofCan() {
        Fixture fixture = fixture();
        var binding = store.find(fixture.membership(), PLATFORM).orElseThrow();
        Instant now = Instant.now();
        UUID oldObservation = store.startObservation(binding, now, false, null);
        UUID current = store.startObservation(binding, now, false, null);
        var terminal = state(fixture, "canceled", false);
        assertThat(store.apply(binding, terminal, oldObservation, now, true)).isFalse();
        assertThat(store.apply(binding, terminal, current, now, false)).isTrue();
        assertThat(lifecycle.memberships(fixture.owner(), fixture.slug(), true, 0, 1).items()).hasSize(1);

        when(stripe.read(any())).thenReturn(terminal);
        when(stripe.canReleasePurchase(any(), eq(terminal))).thenReturn(true);
        lifecycle.reconcile(fixture.membership());
        assertThat(lifecycle.memberships(fixture.owner(), fixture.slug(), true, 0, 1).items()).isEmpty();
        assertThat(lifecycle.membership(fixture.owner(), fixture.membership()).subscriptionStatus()).isEqualTo("canceled");
        assertThat(lifecycle.membership(fixture.owner(), fixture.membership()).status()).isEqualTo("PAYMENT_CONFIRMED");
    }

    @Test
    void aWebhookObservationCannotSupersedeTheMutationConfirmation() {
        Fixture fixture = fixture();
        when(stripe.read(any())).thenReturn(state(fixture, "active", true), state(fixture, "active", false));
        doAnswer(call -> {
            assertThatThrownBy(() -> lifecycle.reconcile(fixture.membership()))
                    .isInstanceOf(ApiProblem.class).hasMessageContaining("already in progress");
            return null;
        }).when(stripe).setCancellation(any(), eq(false), any());

        assertThat(lifecycle.schedule(fixture.owner(), fixture.membership(), false).cancelAtPeriodEnd()).isFalse();
        assertThat(jdbc.sql("select status from stripe_subscription_operations where subscription_id=?")
                .param(fixture.membership()).query(String.class).single()).isEqualTo("APPLIED");
        lifecycle.reconcile(fixture.membership());
    }

    private Fixture fixture() {
        UUID owner = newUser();
        UUID creatorUser = newUser();
        UUID creator = UUID.randomUUID();
        UUID tier = UUID.randomUUID();
        UUID price = UUID.randomUUID();
        UUID productMap = UUID.randomUUID();
        UUID checkout = UUID.randomUUID();
        UUID subscription = UUID.randomUUID();
        String customer = "cus_" + compact(owner);
        String providerPrice = "price_" + compact(price);
        String slug = "creator-" + compact(creator);
        jdbc.sql("""
                insert into creator_profiles(id,user_id,slug,display_name,tagline,about,publication_status,
                    onboarding_rules_version,onboarding_accepted_at,published_at)
                values (?, ?, ?, 'Lifecycle Creator', 'Sandbox', 'Fixture.', 'PUBLISHED', 'creator-guidelines-v1', now(), now())
                """).params(creator, creatorUser, slug).update();
        jdbc.sql("insert into creator_membership_settings(creator_id,currency) values (?, 'PLN')").param(creator).update();
        jdbc.sql("insert into membership_tiers(id,creator_id,name,description,sort_order) values (?, ?, 'Tier', 'Fixture.', 0)")
                .params(tier, creator).update();
        jdbc.sql("""
                insert into tier_prices(id,tier_id,creator_id,billing_interval,amount_minor,currency,version_number)
                values (?, ?, ?, 'MONTHLY', 2000, 'PLN', 1)
                """).params(price, tier, creator).update();
        jdbc.sql("""
                insert into stripe_products(id,tier_id,platform_account_id,environment,stripe_product_id,creation_name,created_at)
                values(?, ?, ?, 'sandbox', ?, 'Tier', now())
                """).params(productMap, tier, PLATFORM, "prod_" + compact(tier)).update();
        jdbc.sql("""
                insert into stripe_prices(id,tier_id,tier_price_id,stripe_product_mapping_id,platform_account_id,environment,
                    stripe_price_id,amount_minor,currency,billing_interval,created_at)
                values(gen_random_uuid(), ?, ?, ?, ?, 'sandbox', ?, 2000, 'PLN', 'MONTHLY', now())
                """).params(tier, price, productMap, PLATFORM, providerPrice).update();
        jdbc.sql("""
                insert into stripe_customers(id,user_id,platform_account_id,environment,stripe_customer_id,created_at)
                values(gen_random_uuid(), ?, ?, 'sandbox', ?, now())
                """).params(owner, PLATFORM, customer).update();
        jdbc.sql("""
                insert into checkout_sessions(id,subscriber_user_id,creator_id,tier_id,tier_price_id,platform_account_id,
                    environment,stripe_customer_id,stripe_price_id,destination_account_id,stripe_session_id,creator_slug,
                    creator_name,tier_name,amount_minor,currency,billing_interval,fee_percent,status,success_url,cancel_url,
                    created_at,updated_at,expires_at,paid_at,provider_create_started_at,subscription_status)
                values (?, ?, ?, ?, ?, ?, 'sandbox', ?, ?, ?, ?, ?, 'Creator', 'Tier', 2000, 'PLN','MONTHLY',10,
                    'PAYMENT_CONFIRMED','unused','unused',now(),now(),now()+interval '1 hour',now(),now(),'active')
                """).params(checkout, owner, creator, tier, price, PLATFORM, customer, providerPrice,
                "acct_" + compact(creator), "cs_test_" + compact(checkout), slug).update();
        jdbc.sql("""
                insert into stripe_subscriptions(id,checkout_id,environment,platform_account_id,stripe_subscription_id,
                    provider_status,initial_payment_status,created_at,last_synced_at)
                values(?, ?, 'sandbox', ?, ?, 'active', 'CONFIRMED', now(), now())
                """).params(subscription, checkout, PLATFORM, "sub_" + compact(subscription)).update();
        return new Fixture(owner, checkout, subscription, slug);
    }

    private UUID newUser() {
        UUID user = UUID.randomUUID();
        String name = "test_" + compact(user).substring(0, 12);
        jdbc.sql("insert into users(id,email,username,password_hash,status) values (?, ?, ?, ?, 'ACTIVE')")
                .params(user, name + "@example.test", name, passwords.encode(UUID.randomUUID().toString())).update();
        return user;
    }

    private static SubscriptionModels.ProviderState state(Fixture fixture, String status, boolean scheduled) {
        return state(fixture, status, scheduled, null);
    }

    private static SubscriptionModels.ProviderState state(Fixture fixture, String status, boolean scheduled, Boolean testClock) {
        return new SubscriptionModels.ProviderState(status, "si_" + compact(fixture.membership()), START, START, END, scheduled,
                scheduled ? END : null, null, "canceled".equals(status) ? END : null,
                "in_" + compact(fixture.membership()), false, testClock);
    }

    private List<String> notificationKinds(Fixture fixture) {
        return jdbc.sql("select kind from outbox_events where resource_id=? and recipient_id=?")
                .params(fixture.membership(), fixture.owner()).query(String.class).list();
    }

    private static String compact(UUID id) { return id.toString().replace("-", ""); }

    private record Fixture(UUID owner, UUID checkout, UUID membership, String slug) {}
}
