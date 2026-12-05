package com.creatorhub.billing.payment;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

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
}
