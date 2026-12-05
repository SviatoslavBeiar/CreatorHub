package com.creatorhub.billing.checkout;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface StripeCheckoutGateway {
    String product(UUID operation, UUID tierId, String name, String existingId);
    void renameProduct(String productId, String name);
    String price(UUID operation, UUID priceId, String productId, long amountMinor, String currency, String interval,
                 String existingId);
    String customer(UUID operation, UUID subscriberId);
    Session createSession(SessionRequest request);
    Session session(String sessionId);
    Optional<Session> findSession(UUID checkoutId, String customerId, Instant startedAt);
    void expire(String sessionId, UUID checkoutId);

    record SessionRequest(UUID checkoutId, String customer, String price, String destination, BigDecimal fee,
                          Instant expiresAt, String successUrl, String cancelUrl) { }

    record Session(String id, boolean livemode, String mode, String status, String paymentStatus, String customer,
                   String clientReferenceId, String checkoutMetadataId, Long amountTotal, String currency,
                   Instant expiresAt, String url, String priceId, Long quantity) {
        @Override public String toString() { return "StripeCheckoutSession[status=" + status + "]"; }
    }
}
