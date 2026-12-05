package com.creatorhub.billing.payment;

import java.time.Instant;
import java.util.UUID;

record PaymentEvidence(String sessionId, String status, Instant expiresAt, Subscription subscription, Payment payment) {
    record Subscription(String id, String status) { }

    record Payment(String invoiceId, String invoicePaymentId, String intentId, String chargeId,
                   String transferId, String applicationFeeId, Long applicationFeeMinor, Instant paidAt) { }

    record Event(String id, String type, String objectId, UUID checkoutHint, String subscriptionHint,
                 boolean initialInvoice) {
        boolean checkout() {
            return type.startsWith("checkout.session.");
        }

        boolean deferred() {
            return (type.startsWith("invoice.") && !initialInvoice) || "customer.subscription.deleted".equals(type);
        }
    }
}
