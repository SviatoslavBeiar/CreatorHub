package com.creatorhub.billing.subscription;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

final class SubscriptionModels {
    static final Set<String> STATES = Set.of("active", "incomplete", "incomplete_expired",
            "trialing", "past_due", "unpaid", "canceled", "paused");
    private static final Set<String> MANAGEABLE = Set.of("active", "trialing", "past_due", "unpaid");

    private SubscriptionModels() {}

    record Binding(UUID id, UUID checkout, String providerId, String customer, String price, String destination, String itemId,
                   long amountMinor, String currency, String interval, BigDecimal fee, String initialPaymentStatus) {}

    record ProviderState(String status, String itemId, Instant startedAt, Instant periodStart, Instant periodEnd, boolean cancelAtPeriodEnd,
                         Instant cancelAt, Instant canceledAt, Instant endedAt, String latestInvoice, boolean scheduledByOtherFlow,
                         Boolean providerTestClock) {
        ProviderState(String status, String itemId, Instant startedAt, Instant periodStart, Instant periodEnd, boolean cancelAtPeriodEnd,
                      Instant cancelAt, Instant canceledAt, Instant endedAt, String latestInvoice, boolean scheduledByOtherFlow) {
            this(status, itemId, startedAt, periodStart, periodEnd, cancelAtPeriodEnd, cancelAt, canceledAt, endedAt, latestInvoice,
                    scheduledByOtherFlow, null);
        }

        boolean terminal() { return "canceled".equals(status) || "incomplete_expired".equals(status); }
        boolean canChange() { return MANAGEABLE.contains(status) && !scheduledByOtherFlow; }
        boolean matches(boolean desiredCancel) {
            return canChange() && cancelAtPeriodEnd == desiredCancel && (desiredCancel || cancelAt == null);
        }
    }

    record Operation(UUID id, UUID membershipId, boolean desiredCancel, Instant createdAt, UUID claimToken, boolean firstClaim) {}

    record Entry(UUID id, UUID checkoutId, UUID tierPriceId, String status, String creatorSlug, String creatorName, String creatorAvatarUrl, String tierName,
                 long amountMinor, String currency, String billingInterval, Instant createdAt, Instant expiresAt, Instant paidAt,
                 String subscriptionStatus, String initialPaymentStatus, Instant subscriptionStartedAt, Instant billingPeriodStart, Instant billingPeriodEnd,
                 boolean cancelAtPeriodEnd, Instant cancelAt, Instant endedAt, String latestInvoiceStatus,
                 String latestInvoicePaymentState, Instant lastSyncedAt, String syncStatus, Instant nextBillingAt,
                 Instant verifiedPaidThrough, boolean canCancel, boolean canResume) {}

    record Invoice(UUID id, String status, String billingReason, String currency, long amountDueMinor, long amountPaidMinor,
                   long amountRemainingMinor, Instant periodStart, Instant periodEnd, Instant createdAt, Instant paidAt,
                   Instant nextPaymentAttempt, String paymentState) {}

    record Page<T>(List<T> items, long total, int page, int size) {}

    static boolean manageable(String status) {
        return MANAGEABLE.contains(status);
    }
}
