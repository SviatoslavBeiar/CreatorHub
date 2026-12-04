package com.creatorhub.billing.connect;

import java.time.Duration;

import com.creatorhub.shared.exception.ApiProblem;
import org.springframework.http.HttpStatus;

final class ConnectProblems {
    private ConnectProblems() {}

    static ApiProblem disabled() {
        return new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "stripe_not_configured",
                "Stripe Connect is unavailable in this environment.");
    }

    static ApiProblem unavailable() {
        return new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "stripe_unavailable",
                "Stripe is temporarily unavailable. Try again later.");
    }

    static ApiProblem platformMismatch() {
        return new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "stripe_platform_mismatch",
                "Stripe Connect is unavailable for this environment.");
    }

    static ApiProblem accountUnavailable() {
        return new ApiProblem(HttpStatus.CONFLICT, "stripe_account_unavailable",
                "This Stripe account is unavailable for the requested action.");
    }

    static ApiProblem dashboardUnavailable() {
        return new ApiProblem(HttpStatus.CONFLICT, "stripe_dashboard_unavailable",
                "Complete the required onboarding steps before opening the Stripe Dashboard.");
    }

    static ApiProblem countryLocked() {
        return new ApiProblem(HttpStatus.CONFLICT, "stripe_country_locked",
                "The country cannot be changed after starting the connection.");
    }

    static ApiProblem unsupportedCountry() {
        return new ApiProblem(HttpStatus.BAD_REQUEST, "stripe_unsupported_country",
                "This country is unavailable for Stripe Connect.");
    }

    static ApiProblem creationUncertain() {
        return new ApiProblem(HttpStatus.CONFLICT, "stripe_creation_uncertain",
                "This connection needs to be reconciled. Contact CreatorHub support before trying again.");
    }

    static ApiProblem limited(Duration retryAfter) {
        return new ApiProblem(HttpStatus.TOO_MANY_REQUESTS, "stripe_rate_limited",
                "Too many Stripe Connect requests. Try again shortly.", retryAfter);
    }
}
