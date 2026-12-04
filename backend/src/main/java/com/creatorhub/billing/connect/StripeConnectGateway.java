package com.creatorhub.billing.connect;

import java.util.Optional;
import java.util.UUID;

/** Boundary between CreatorHub's account lifecycle and Stripe's hosted services. */
public interface StripeConnectGateway {
    void verifyPlatform();

    Account create(UUID operationId, String country);

    Optional<Account> retrieve(String accountId);

    String onboardingLink(String accountId);

    String dashboardLink(String accountId);

    record Account(String id, String country, boolean detailsSubmitted, boolean cardPaymentsActive,
                   boolean transfersActive, boolean chargesEnabled, boolean payoutsEnabled, int currentlyDue,
                   int pastDue, int pendingVerification, boolean restricted, boolean underReview) {

        public Account(String id, String country, boolean detailsSubmitted, boolean cardPaymentsActive,
                       boolean transfersActive, boolean chargesEnabled, boolean payoutsEnabled, int currentlyDue,
                       int pastDue, int pendingVerification, boolean restricted) {
            this(id, country, detailsSubmitted, cardPaymentsActive, transfersActive, chargesEnabled,
                    payoutsEnabled, currentlyDue, pastDue, pendingVerification, restricted, false);
        }
    }
}
