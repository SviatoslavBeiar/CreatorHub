package com.creatorhub.billing.payment;

enum FinancialValidity {
    UNKNOWN, VALID, PARTIALLY_REFUNDED, REFUNDED, REVERSED, DISPUTED, CONFLICT;

    boolean eligible() {
        return this == VALID || this == PARTIALLY_REFUNDED;
    }
}
