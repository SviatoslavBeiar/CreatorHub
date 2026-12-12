package com.creatorhub.billing.checkout;

import com.creatorhub.shared.exception.ApiProblem;
import java.time.Duration;
import org.springframework.http.HttpStatus;

final class CheckoutProblems {
    private CheckoutProblems() {}

    static ApiProblem disabled() {
        return new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "billing_checkout_disabled", "Sandbox Checkout is unavailable.");
    }

    static ApiProblem priceUnavailable() {
        return new ApiProblem(HttpStatus.CONFLICT, "billing_price_unavailable",
                "This offer is no longer available for Checkout. Choose and confirm a current offer.");
    }

    static ApiProblem incompatible() {
        return new ApiProblem(HttpStatus.CONFLICT, "billing_purchase_conflict",
                "A purchase for this creator is already pending or confirmed. Review your memberships or resume the original checkout.");
    }

    static ApiProblem currencyConflict() {
        return new ApiProblem(HttpStatus.CONFLICT, "billing_checkout_currency_conflict",
                "Stripe requires your active memberships and pending checkouts to use one currency. Review My memberships before switching currencies.");
    }

    static ApiProblem selfPurchase() {
        return new ApiProblem(HttpStatus.CONFLICT, "billing_self_purchase", "You cannot purchase your own membership.");
    }

    static ApiProblem missing() {
        return new ApiProblem(HttpStatus.NOT_FOUND, "billing_checkout_not_found", "Checkout was not found.");
    }

    static ApiProblem reconciliation() {
        return new ApiProblem(HttpStatus.CONFLICT, "billing_reconciliation_required",
                "The original provider operation requires reconciliation. A replacement purchase cannot be started.");
    }

    static ApiProblem unavailable() {
        return new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "billing_provider_unavailable",
                "Stripe could not complete this operation. You can retry the same Checkout operation shortly.");
    }

    static ApiProblem busy(Duration delay) {
        return new ApiProblem(HttpStatus.TOO_MANY_REQUESTS, "billing_checkout_busy",
                "Checkout is being synchronized. Wait briefly before trying again.", delay);
    }

    static ApiProblem invalidSession() {
        return new ApiProblem(HttpStatus.UNAUTHORIZED, "invalid_session", "A valid session is required.");
    }
}
