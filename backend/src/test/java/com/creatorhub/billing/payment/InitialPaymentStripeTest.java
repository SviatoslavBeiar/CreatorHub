package com.creatorhub.billing.payment;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InitialPaymentStripeTest {
    @Test
    void acceptsOnlyAnExactFeeOrStripeMinorUnitRounding() {
        var tenPercent = new BigDecimal("10");
        assertThat(InitialPaymentStripe.feeMatches(2_000, tenPercent, 200)).isTrue();
        assertThat(InitialPaymentStripe.feeMatches(20_000, tenPercent, 2_000)).isTrue();
        assertThat(InitialPaymentStripe.feeMatches(20_000, tenPercent, 1_999)).isFalse();
        assertThat(InitialPaymentStripe.feeMatches(2_005, tenPercent, 200)).isTrue();
        assertThat(InitialPaymentStripe.feeMatches(2_005, tenPercent, 201)).isTrue();
        assertThat(InitialPaymentStripe.feeMatches(2_005, tenPercent, 202)).isFalse();
        assertThat(InitialPaymentStripe.feeMatches(2_000, BigDecimal.ZERO, 0)).isTrue();
        assertThat(InitialPaymentStripe.feeMatches(2_000, BigDecimal.ZERO, -1)).isFalse();
    }

    @Test
    void recordsOnlyFeesInTheChargeCurrency() {
        assertThat(InitialPaymentStripe.feeInPresentmentCurrency("USD", null, "usd", 100L)).isEqualTo(100L);
        assertThat(InitialPaymentStripe.feeInPresentmentCurrency("USD", 100L, "pln", 370L)).isEqualTo(100L);
        assertThat(InitialPaymentStripe.feeInPresentmentCurrency("USD", null, "pln", 370L)).isNull();
        assertThatThrownBy(() -> InitialPaymentStripe.feeInPresentmentCurrency("PLN", null, "usd", 100L))
                .isInstanceOf(com.creatorhub.shared.exception.ApiProblem.class);
    }
}
