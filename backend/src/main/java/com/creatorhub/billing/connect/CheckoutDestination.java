package com.creatorhub.billing.connect;

import com.creatorhub.billing.connect.ConnectModels.ConnectedAccount;
import com.creatorhub.shared.exception.ApiProblem;
import java.time.Clock;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class CheckoutDestination {
    private final ConnectStorage storage;
    private final StripeConnectSettings settings;
    private final StripeConnectGateway gateway;
    private final Clock clock;
    private final boolean checkoutEnabled;

    CheckoutDestination(ConnectStorage storage, StripeConnectSettings settings, StripeConnectGateway gateway, Clock clock,
                        @Value("${creatorhub.stripe.checkout.enabled:false}") boolean checkoutEnabled) {
        this.storage = storage;
        this.settings = settings;
        this.gateway = gateway;
        this.clock = clock;
        this.checkoutEnabled = checkoutEnabled;
    }

    public boolean enabled() {
        return checkoutEnabled && settings.enabled();
    }

    public boolean ready(UUID creatorId) {
        return enabled() && storage.findCheckoutDestination(creatorId).filter(ConnectedAccount::connected)
                .filter(account -> settings.platformCountry().equals(account.country()))
                .map(account -> account.summary(settings, clock.instant(), true, true).checkoutAvailable())
                .orElse(false);
    }

    public String require(UUID creatorId) {
        if (!enabled()) {
            throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "checkout_disabled", "Sandbox checkout is unavailable.");
        }
        ConnectedAccount mapping = storage.findCheckoutDestination(creatorId).filter(ConnectedAccount::connected)
                .filter(account -> settings.platformCountry().equals(account.country())).orElseThrow(CheckoutDestination::unavailable);
        StripeConnectGateway.Account account = gateway.retrieve(mapping.stripeAccountId()).orElseThrow(CheckoutDestination::unavailable);
        if (!mapping.stripeAccountId().equals(account.id()) || !mapping.country().equals(account.country())
                || !account.detailsSubmitted() || account.restricted() || account.pastDue() != 0
                || !account.transfersActive() || !account.cardPaymentsActive() || !account.chargesEnabled()
                || storage.findCheckoutDestination(creatorId).filter(ConnectedAccount::connected)
                .filter(current -> current.version() == mapping.version()).isEmpty()) {
            throw unavailable();
        }
        return account.id();
    }

    private static ApiProblem unavailable() {
        return new ApiProblem(HttpStatus.CONFLICT, "checkout_destination_unavailable", "This creator cannot accept membership purchases right now.");
    }
}
