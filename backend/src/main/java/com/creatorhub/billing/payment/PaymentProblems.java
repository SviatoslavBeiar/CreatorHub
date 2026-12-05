package com.creatorhub.billing.payment;

import com.creatorhub.shared.exception.ApiProblem;
import org.springframework.http.HttpStatus;

final class PaymentProblems {
    private PaymentProblems() { }

    static ApiProblem unavailable() {
        return new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "billing_provider_unavailable",
                "Stripe could not provide the checkout status. Try again shortly.");
    }

    static ApiProblem mismatch() {
        return new ApiProblem(HttpStatus.CONFLICT, "billing_reconciliation_required",
                "The payment needs reconciliation before another purchase can begin.");
    }

    static ApiProblem notFound() {
        return new ApiProblem(HttpStatus.NOT_FOUND, "billing_checkout_not_found", "The billing record is unavailable.");
    }
}
