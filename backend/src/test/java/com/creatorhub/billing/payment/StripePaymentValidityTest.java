package com.creatorhub.billing.payment;

import com.stripe.model.Charge;
import com.stripe.model.Dispute;
import com.stripe.model.StripeCollection;
import com.stripe.model.Transfer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class StripePaymentValidityTest {
    @Test
    void distinguishesPartialRefundFullRefundAndIndependentTransferReversal() {
        var charge = charge();
        var transfer = new Transfer();
        transfer.setCurrency("pln");
        transfer.setReversed(false);
        transfer.setAmountReversed(0L);
        assertThat(StripePaymentValidity.adjustment(charge, transfer, 500L)).isEqualTo(FinancialValidity.VALID);

        charge.setAmountRefunded(100L);
        transfer.setAmountReversed(100L);
        assertThat(StripePaymentValidity.adjustment(charge, transfer, 500L)).isEqualTo(FinancialValidity.PARTIALLY_REFUNDED);
        transfer.setAmountReversed(101L);
        assertThat(StripePaymentValidity.adjustment(charge, transfer, 500L)).isEqualTo(FinancialValidity.REVERSED);
        charge.setAmountRefunded(500L);
        charge.setRefunded(true);
        assertThat(StripePaymentValidity.adjustment(charge, transfer, 500L)).isEqualTo(FinancialValidity.REFUNDED);

        assertThat(StripePaymentValidity.adjustment(charge(), null, 500L)).isEqualTo(FinancialValidity.UNKNOWN);
    }

    @Test
    void doesNotCompareTransferReversalsWithRefundsInADifferentCurrency() {
        var charge = charge();
        charge.setCurrency("usd");
        charge.setAmountRefunded(100L);
        var transfer = new Transfer();
        transfer.setCurrency("pln");
        transfer.setAmountReversed(0L);
        transfer.setReversed(false);
        assertThat(StripePaymentValidity.adjustment(charge, transfer, 1_000)).isEqualTo(FinancialValidity.PARTIALLY_REFUNDED);
        transfer.setAmountReversed(60L);
        assertThat(StripePaymentValidity.adjustment(charge, transfer, 1_000)).isEqualTo(FinancialValidity.UNKNOWN);
        transfer.setReversed(true);
        assertThat(StripePaymentValidity.adjustment(charge, transfer, 1_000)).isEqualTo(FinancialValidity.REVERSED);
    }

    @Test
    void restoresCoverageOnWonDisputeOnlyWithMatchingAuthoritativeCharge() {
        var charge = charge();
        charge.setDisputed(true);
        var disputes = new StripeCollection<Dispute>();
        disputes.setHasMore(false);
        disputes.setData(List.of());
        assertThat(StripePaymentValidity.disputes(charge, disputes, FinancialValidity.VALID)).isEqualTo(FinancialValidity.UNKNOWN);

        var dispute = new Dispute();
        dispute.setCharge(charge.getId());
        dispute.setLivemode(false);
        disputes.setData(List.of(dispute));
        dispute.setStatus("needs_response");
        assertThat(StripePaymentValidity.disputes(charge, disputes, FinancialValidity.VALID)).isEqualTo(FinancialValidity.DISPUTED);
        dispute.setStatus("lost");
        assertThat(StripePaymentValidity.disputes(charge, disputes, FinancialValidity.VALID)).isEqualTo(FinancialValidity.DISPUTED);
        dispute.setStatus("won");
        assertThat(StripePaymentValidity.disputes(charge, disputes, FinancialValidity.VALID)).isEqualTo(FinancialValidity.VALID);
        dispute.setCharge("ch_other");
        assertThat(StripePaymentValidity.disputes(charge, disputes, FinancialValidity.VALID)).isEqualTo(FinancialValidity.UNKNOWN);
        disputes.setHasMore(true);
        assertThat(StripePaymentValidity.disputes(charge, disputes, FinancialValidity.VALID)).isEqualTo(FinancialValidity.UNKNOWN);
    }

    private static Charge charge() {
        var charge = new Charge();
        charge.setId("ch_fixture");
        charge.setCurrency("pln");
        charge.setDisputed(false);
        charge.setRefunded(false);
        charge.setAmountRefunded(0L);
        return charge;
    }
}
