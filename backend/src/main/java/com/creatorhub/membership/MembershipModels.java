package com.creatorhub.membership;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.creatorhub.billing.checkout.StripeCheckoutSettings;
import com.creatorhub.shared.exception.ApiProblem;
import org.springframework.http.HttpStatus;

final class MembershipModels {
    static final int MAX_TIERS = 10;
    static final int MAX_BENEFITS = 10;
    static final long HARD_MAX_AMOUNT = 1_000_000_000;

    private MembershipModels() {}

    enum Status { DRAFT, PUBLISHED, ARCHIVED }

    enum Currency { USD, EUR, PLN, GBP }

    enum Interval {
        MONTHLY, YEARLY;

        static Interval fromPath(String value) {
            return switch (value) {
                case "monthly" -> MONTHLY;
                case "yearly" -> YEARLY;
                default -> throw invalid("Choose the monthly or yearly billing interval.");
            };
        }
    }

    record Tier(UUID id, String name, String description, Status status, int sortOrder,
                Instant firstPublishedAt, Instant archivedAt) {
        void requireEditable() {
            if (status == Status.ARCHIVED) {
                throw conflict("tier_not_editable", "Archived tiers cannot be changed.");
            }
        }
    }

    record Price(UUID id, Interval billingInterval, long amountMinor, Currency currency,
                 int versionNumber, Instant createdAt, Instant retiredAt) {
        PublicPrice publicOffer(boolean checkoutReady) {
            return new PublicPrice(id, amountMinor, currency, billingInterval,
                    checkoutReady && StripeCheckoutSettings.supports(currency.name(), amountMinor));
        }
    }

    record Offers(Price monthly, Price yearly) {
        static Offers from(List<Price> prices) {
            Price monthly = null;
            Price yearly = null;
            for (Price price : prices) {
                switch (price.billingInterval()) {
                    case MONTHLY -> monthly = price;
                    case YEARLY -> yearly = price;
                }
            }
            return new Offers(monthly, yearly);
        }

        boolean available() {
            return monthly != null || yearly != null;
        }

        Price current(Interval interval) {
            return interval == Interval.MONTHLY ? monthly : yearly;
        }

        Integer annualSavings() {
            if (monthly == null || yearly == null || monthly.currency() != yearly.currency()) {
                return null;
            }
            long twelveMonths = Math.multiplyExact(monthly.amountMinor(), 12);
            long saved = twelveMonths - yearly.amountMinor();
            if (saved <= 0) {
                return null;
            }
            int percent = (int) (Math.multiplyExact(saved, 100) / twelveMonths);
            return percent > 0 ? percent : null;
        }
    }

    record OwnerTier(UUID id, String name, String description, Status status, int sortOrder, List<String> benefits,
                     Price monthlyPrice, Price yearlyPrice, Integer annualSavingsPercent, Instant firstPublishedAt,
                     Instant archivedAt, List<String> readiness) {
        static OwnerTier from(Tier tier, List<String> benefits, Offers offers) {
            return new OwnerTier(tier.id(), tier.name(), tier.description(), tier.status(), tier.sortOrder(), benefits,
                    offers.monthly(), offers.yearly(), offers.annualSavings(), tier.firstPublishedAt(), tier.archivedAt(),
                    MembershipModels.readiness(tier, offers));
        }
    }

    record PublicPrice(UUID tierPriceId, long amountMinor, Currency currency, Interval billingInterval,
                       boolean checkoutAvailable) {}

    record PublicTier(UUID id, String name, String description, int sortOrder, List<String> benefits,
                      PublicPrice monthlyPrice, PublicPrice yearlyPrice, Integer annualSavingsPercent) {
        static PublicTier from(Tier tier, List<String> benefits, Offers offers, boolean checkoutReady) {
            return new PublicTier(tier.id(), tier.name(), tier.description(), tier.sortOrder(), benefits,
                    offers.monthly() == null ? null : offers.monthly().publicOffer(checkoutReady),
                    offers.yearly() == null ? null : offers.yearly().publicOffer(checkoutReady), offers.annualSavings());
        }
    }

    record Workspace(Currency currency, long maxAmountMinor, List<OwnerTier> tiers) {}

    record PriceHistory(Currency currency, long maxAmountMinor, List<Price> prices) {}

    record PublicTiers(List<PublicTier> tiers) {}

    static List<String> readiness(Tier tier, Offers offers) {
        if (tier.status() == Status.ARCHIVED) {
            return List.of("Archived tiers cannot be published.");
        }
        List<String> missing = new ArrayList<>(2);
        if (tier.description().isBlank()) {
            missing.add("Add a tier description.");
        }
        if (!offers.available()) {
            missing.add("Configure a monthly or yearly price.");
        }
        return List.copyOf(missing);
    }

    static ApiProblem invalid(String message) {
        return new ApiProblem(HttpStatus.BAD_REQUEST, "validation_failed", message);
    }

    static ApiProblem conflict(String code, String message) {
        return new ApiProblem(HttpStatus.CONFLICT, code, message);
    }

    static ApiProblem missingTier() {
        return new ApiProblem(HttpStatus.NOT_FOUND, "tier_not_found", "This membership tier is unavailable.");
    }

    static ApiProblem missingCreator() {
        return new ApiProblem(HttpStatus.NOT_FOUND, "creator_not_found", "This creator page is unavailable.");
    }
}
