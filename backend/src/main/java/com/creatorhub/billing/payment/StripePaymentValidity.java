package com.creatorhub.billing.payment;

import com.stripe.StripeClient;
import com.stripe.exception.StripeException;
import com.stripe.model.Charge;
import com.stripe.model.Dispute;
import com.stripe.model.StripeCollection;
import com.stripe.model.Transfer;
import com.stripe.param.DisputeListParams;

import java.util.Set;

/** Authoritative adjustment observations do not rewrite the recorded payment. */
final class StripePaymentValidity {
    private StripePaymentValidity() { }

    static FinancialValidity observe(StripeClient client, Charge charge, Transfer transfer, long amount) throws StripeException {
        FinancialValidity adjustment = adjustment(charge, transfer, amount);
        if (!adjustment.eligible()) {
            return adjustment;
        }
        var disputes = client.v1().disputes().list(DisputeListParams.builder().setCharge(charge.getId()).setLimit(10L).build());
        return disputes(charge, disputes, adjustment);
    }

    static FinancialValidity adjustment(Charge charge, Transfer transfer, long amount) {
        Long refunded = charge.getAmountRefunded();
        if (Boolean.TRUE.equals(charge.getRefunded()) || refunded != null && refunded == amount) {
            return FinancialValidity.REFUNDED;
        }
        if (refunded == null || refunded < 0 || refunded > amount || !Boolean.FALSE.equals(charge.getRefunded())
                || transfer == null || transfer.getAmountReversed() == null || transfer.getAmountReversed() < 0
                || transfer.getReversed() == null || charge.getDisputed() == null) {
            return FinancialValidity.UNKNOWN;
        }
        if (Boolean.TRUE.equals(transfer.getReversed()) || refunded == 0 && transfer.getAmountReversed() > 0) {
            return FinancialValidity.REVERSED;
        }
        if (transfer.getAmountReversed() > 0) {
            if (charge.getCurrency() == null || !charge.getCurrency().equals(transfer.getCurrency())) {
                return FinancialValidity.UNKNOWN;
            }
            if (transfer.getAmountReversed() > refunded) return FinancialValidity.REVERSED;
        }
        return refunded > 0 ? FinancialValidity.PARTIALLY_REFUNDED : FinancialValidity.VALID;
    }

    static FinancialValidity disputes(Charge charge, StripeCollection<Dispute> disputes, FinancialValidity adjustment) {
        if (!Boolean.FALSE.equals(disputes.getHasMore()) || disputes.getData() == null
                || disputes.getData().isEmpty() && Boolean.TRUE.equals(charge.getDisputed())) {
            return FinancialValidity.UNKNOWN;
        }
        for (var dispute : disputes.getData()) {
            if (!Boolean.FALSE.equals(dispute.getLivemode()) || !charge.getId().equals(dispute.getCharge())
                    || dispute.getStatus() == null) {
                return FinancialValidity.UNKNOWN;
            }
            if (!Set.of("won", "warning_closed").contains(dispute.getStatus())) {
                return FinancialValidity.DISPUTED;
            }
        }
        return adjustment;
    }
}
