package com.creatorhub.billing.checkout;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;

import static com.creatorhub.billing.checkout.CheckoutModels.*;

@Service
class CheckoutCatalog {
    static final Duration REPLAY_WINDOW = Duration.ofHours(23);
    private final CheckoutStorage storage;
    private final StripeCheckoutGateway stripe;
    private final Clock clock;

    CheckoutCatalog(CheckoutStorage storage, StripeCheckoutGateway stripe, Clock clock) {
        this.storage = storage;
        this.stripe = stripe;
        this.clock = clock;
    }

    String price(Offer offer) {
        ProductMapping product = storage.reserveProduct(offer, clock.instant());
        if (product.providerId() == null) verifyReplayWindow(product.createdAt());
        String productId = stripe.product(product.id(), offer.tierId(),
                product.providerId() == null ? product.creationName() : offer.tierName(), product.providerId());
        providerId(productId, "prod_");
        if (product.providerId() == null) {
            storage.attachProduct(product.id(), productId);
            if (!product.creationName().equals(offer.tierName())) stripe.renameProduct(productId, offer.tierName());
        } else if (!product.providerId().equals(productId)) {
            throw CheckoutProblems.reconciliation();
        }

        Mapping price = storage.reservePrice(offer, product.id(), clock.instant());
        if (price.providerId() == null) verifyReplayWindow(price.createdAt());
        String priceId = stripe.price(price.id(), offer.priceId(), productId, offer.amountMinor(), offer.currency(),
                offer.interval(), price.providerId());
        providerId(priceId, "price_");
        if (price.providerId() != null && !price.providerId().equals(priceId)) throw CheckoutProblems.reconciliation();
        storage.attachPrice(price.id(), priceId);
        return priceId;
    }

    String customer(UUID user) {
        Mapping mapping = storage.reserveCustomer(user, clock.instant());
        if (mapping.providerId() != null) return mapping.providerId();
        verifyReplayWindow(mapping.createdAt());
        String customer = stripe.customer(mapping.id(), user);
        providerId(customer, "cus_");
        storage.attachCustomer(mapping.id(), customer);
        return customer;
    }

    private void verifyReplayWindow(Instant createdAt) {
        if (!clock.instant().isBefore(createdAt.plus(REPLAY_WINDOW))) throw CheckoutProblems.reconciliation();
    }

    private static void providerId(String value, String prefix) {
        if (value == null || value.length() > 128 || !value.matches(prefix + "[A-Za-z0-9]+")) {
            throw CheckoutProblems.reconciliation();
        }
    }
}
