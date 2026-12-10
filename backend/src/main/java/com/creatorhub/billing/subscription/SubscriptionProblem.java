package com.creatorhub.billing.subscription;

import com.creatorhub.shared.exception.ApiProblem;
import java.time.Duration;
import org.springframework.http.HttpStatus;

final class SubscriptionProblem {
    private SubscriptionProblem() {}

    static ApiProblem missing() {
        return new ApiProblem(HttpStatus.NOT_FOUND, "billing_membership_not_found", "Membership was not found.");
    }

    static ApiProblem unavailable() {
        return new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "billing_provider_unavailable", "Stripe billing is temporarily unavailable.");
    }

    static ApiProblem portalUnavailable() {
        return new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "billing_portal_unavailable", "The Stripe billing portal is unavailable.");
    }

    static ApiProblem mismatch() {
        return new ApiProblem(HttpStatus.CONFLICT, "billing_reconciliation_required", "This membership needs billing reconciliation.");
    }

    static ApiProblem transition() {
        return new ApiProblem(HttpStatus.CONFLICT, "billing_transition_unavailable", "This membership cannot make the requested change.");
    }

    static ApiProblem busy() {
        return new ApiProblem(HttpStatus.TOO_MANY_REQUESTS, "billing_membership_busy", "Membership synchronization is already in progress. Try again shortly.", Duration.ofSeconds(15));
    }

    static ApiProblem pendingMutation() {
        return new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "billing_membership_pending",
                "Stripe has not yet confirmed the requested membership change. Check its status shortly.", Duration.ofMinutes(1));
    }

    static ApiProblem badQuery() {
        return new ApiProblem(HttpStatus.BAD_REQUEST, "invalid_pagination", "Choose valid pagination and membership filters.");
    }
}
