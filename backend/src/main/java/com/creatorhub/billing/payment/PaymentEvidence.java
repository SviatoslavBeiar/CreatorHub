package com.creatorhub.billing.payment;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

record PaymentEvidence(String sessionId, String status, Instant expiresAt, Subscription subscription, Payment payment,
                       Boolean providerTestClock) {
    PaymentEvidence(String sessionId, String status, Instant expiresAt, Subscription subscription, Payment payment) {
        this(sessionId, status, expiresAt, subscription, payment, null);
    }

    record Subscription(String id, String status) { }

    record Payment(String invoiceId, String invoicePaymentId, String intentId, String chargeId,
                   String transferId, String applicationFeeId, Long applicationFeeMinor, Instant paidAt) { }

    record Event(String id, String type, String objectId, UUID checkoutHint, String subscriptionHint,
                 boolean initialInvoice) {
        private static final Set<String> ADJUSTMENTS = Set.of("charge.refunded", "charge.dispute.created",
                "charge.dispute.updated", "charge.dispute.closed", "transfer.reversed");

        boolean checkout() {
            return type.startsWith("checkout.session.");
        }

        static boolean isAdjustment(String type) {
            return type != null && ADJUSTMENTS.contains(type);
        }

    }
}
