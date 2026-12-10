package com.creatorhub.billing.subscription;

import com.creatorhub.shared.exception.ApiProblem;
import com.stripe.model.Price;
import com.stripe.model.Subscription;
import com.stripe.model.SubscriptionItem;
import com.stripe.model.SubscriptionItemCollection;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SubscriptionProviderTest {
    private final SubscriptionModels.Binding binding = new SubscriptionModels.Binding(UUID.randomUUID(), UUID.randomUUID(),
            "sub_Fixture", "cus_Fixture", "price_Fixture", "acct_Fixture", "si_Fixture", 2_000, "PLN", "MONTHLY",
            new BigDecimal("10.00"), "CONFIRMED");

    @Test
    void preservesStripeItemPeriodsAndKeepsScheduledCancellationActive() {
        Subscription subscription = subscription();
        subscription.setCancelAtPeriodEnd(true);
        subscription.setCancelAt(1_711_929_600L);
        var observed = SubscriptionProvider.snapshot(binding, subscription);
        assertThat(observed.status()).isEqualTo("active");
        assertThat(observed.startedAt()).isEqualTo(Instant.ofEpochSecond(1_709_251_200L));
        assertThat(observed.periodStart()).isEqualTo(Instant.ofEpochSecond(1_709_251_200L));
        assertThat(observed.periodEnd()).isEqualTo(Instant.ofEpochSecond(1_711_929_600L));
        assertThat(observed.cancelAt()).isEqualTo(observed.periodEnd());
        assertThat(observed.matches(true)).isTrue();
        assertThat(observed.terminal()).isFalse();
    }

    @Test
    void rejectsUnknownStatusPriceMutationAndChangedFee() {
        Subscription subscription = subscription();
        subscription.setStatus("future_status");
        mismatch(subscription);
        subscription.setStatus("active");
        subscription.getItems().getData().getFirst().getPrice().setId("price_Wrong");
        mismatch(subscription);
        subscription.getItems().getData().getFirst().getPrice().setId(binding.price());
        subscription.setApplicationFeePercent(new BigDecimal("11.00"));
        mismatch(subscription);
    }

    @Test
    void doesNotChangeExternallyScheduledCancellation() {
        Subscription subscription = subscription();
        subscription.setCancelAt(1_711_929_600L);
        var result = SubscriptionProvider.snapshot(binding, subscription);
        assertThat(result.scheduledByOtherFlow()).isTrue();
        assertThat(result.canChange()).isFalse();
    }

    @Test
    void allowsOnlyTheExactSandboxPortalUrl() {
        String url = "https://billing.stripe.com/p/session?secret=test_fixture";
        assertThat(SubscriptionProvider.validatePortalUrl(url)).isEqualTo(url);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://billing.stripe.com.attacker.invalid/p/session?secret=test_fixture",
            "https://billing.stripe.com@attacker.invalid/p/session?secret=test_fixture",
            "http://billing.stripe.com/p/session?secret=test_fixture",
            "https://billing.stripe.com/p/session/extra?secret=test_fixture",
            "https://billing.stripe.com/p/session?secret=live_fixture",
            "https://billing.stripe.com/p/session?secret=test_fixture&return_url=https://attacker.invalid",
            "https://billing.stripe.com/p/session?secret=test_fixture#fragment"
    })
    void deniesOtherPortalUrls(String url) {
        assertThatThrownBy(() -> SubscriptionProvider.validatePortalUrl(url)).isInstanceOf(ApiProblem.class)
                .hasMessage("The Stripe billing portal is unavailable.");
    }

    private void mismatch(Subscription subscription) {
        assertThatThrownBy(() -> SubscriptionProvider.snapshot(binding, subscription)).isInstanceOf(ApiProblem.class)
                .hasMessage("This membership needs billing reconciliation.");
    }

    private Subscription subscription() {
        var recurring = new Price.Recurring();
        recurring.setInterval("month");
        recurring.setIntervalCount(1L);
        var price = new Price();
        price.setId(binding.price());
        price.setLivemode(false);
        price.setCurrency("pln");
        price.setUnitAmount(binding.amountMinor());
        price.setRecurring(recurring);
        var item = new SubscriptionItem();
        item.setId(binding.itemId());
        item.setQuantity(1L);
        item.setPrice(price);
        item.setCurrentPeriodStart(1_709_251_200L);
        item.setCurrentPeriodEnd(1_711_929_600L);
        var items = new SubscriptionItemCollection();
        items.setData(List.of(item));
        items.setHasMore(false);
        var transfer = new Subscription.TransferData();
        transfer.setDestination(binding.destination());
        var subscription = new Subscription();
        subscription.setId(binding.providerId());
        subscription.setCustomer(binding.customer());
        subscription.setCurrency("pln");
        subscription.setLivemode(false);
        subscription.setMetadata(Map.of("creatorhub_checkout_id", binding.checkout().toString()));
        subscription.setCollectionMethod("charge_automatically");
        subscription.setStartDate(1_709_251_200L);
        subscription.setApplicationFeePercent(new BigDecimal("10"));
        subscription.setStatus("active");
        subscription.setTransferData(transfer);
        subscription.setItems(items);
        return subscription;
    }
}
