package com.creatorhub.billing.checkout;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

final class CheckoutModels {
    private CheckoutModels() {}

    record Offer(UUID priceId, UUID tierId, UUID creatorId, UUID creatorUserId, String creatorSlug,
                 String creatorName, String tierName, long amountMinor, String currency, String interval,
                 boolean eligible) { }

    record Attempt(UUID id, UUID subscriberId, UUID creatorId, UUID tierId, UUID tierPriceId, String creatorSlug,
                   String creatorName, String tierName, String customer, String price, String destination, String session,
                   long amountMinor, String currency, String interval, BigDecimal fee, String status, String successUrl,
                   String cancelUrl, Instant createdAt, Instant expiresAt, Instant paidAt, Instant providerCreateStartedAt,
                   Instant lastRefreshAt, String subscriptionStatus) {
        View view(String url) {
            return new View(id, tierPriceId, status, creatorSlug, creatorName, tierName, amountMinor, currency, interval,
                    createdAt, expiresAt, paidAt, subscriptionStatus, url);
        }

        boolean terminal() {
            return "PAYMENT_CONFIRMED".equals(status) || "EXPIRED".equals(status) || "FAILED".equals(status);
        }
    }

    record View(UUID id, UUID tierPriceId, String status, String creatorSlug, String creatorName, String tierName,
                long amountMinor, String currency, String billingInterval, Instant createdAt, Instant expiresAt,
                Instant paidAt, String subscriptionStatus, @JsonInclude(JsonInclude.Include.NON_NULL) String url) {
        @Override public String toString() { return "CheckoutView[id=" + id + ", status=" + status + "]"; }
    }

    record Mapping(UUID id, String providerId, Instant createdAt) { }

    record ProductMapping(UUID id, String providerId, String creationName, Instant createdAt) { }
}
