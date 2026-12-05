package com.creatorhub.billing.connect;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

final class ConnectModels {
    private ConnectModels() {}

    enum Status {
        NOT_CONNECTED, CREATING, ONBOARDING_REQUIRED, VERIFICATION_PENDING, READY, RESTRICTED, DISCONNECTED, SYNC_ERROR;

        static Status from(StripeConnectGateway.Account account) {
            if (account.restricted()) {
                return RESTRICTED;
            }
            if (!account.detailsSubmitted() || account.currentlyDue() > 0 || account.pastDue() > 0) {
                return ONBOARDING_REQUIRED;
            }
            if (account.underReview() || account.pendingVerification() > 0) {
                return VERIFICATION_PENDING;
            }
            return account.cardPaymentsActive() && account.chargesEnabled() && account.transfersActive()
                    && account.payoutsEnabled() ? READY : RESTRICTED;
        }
    }

    record Requirements(int currentlyDue, int pastDue, int pendingVerification) {}

    record Actions(boolean connect, boolean onboarding, boolean refresh, boolean dashboard) {}

    record Summary(boolean enabled, boolean sandbox, Status status, String country, List<String> supportedCountries,
                   boolean detailsSubmitted, boolean paymentReady, boolean payoutReady, Requirements requirements,
                   Instant lastSyncedAt, boolean fresh, Actions actions, boolean checkoutEnabled, boolean checkoutAvailable) {}

    record ConnectedAccount(UUID id, String stripeAccountId, String country, Status status, boolean detailsSubmitted,
                            boolean cardPaymentsActive, boolean transfersActive, boolean chargesEnabled,
                            boolean payoutsEnabled, boolean providerRestricted, Requirements requirements,
                            Instant createdAt, Instant lastSyncAttemptAt, Instant lastSyncedAt, long version) {
        private static final Duration CREATION_WINDOW = Duration.ofHours(23);

        boolean connected() {
            return stripeAccountId != null && status != Status.DISCONNECTED;
        }

        boolean creationRetryAvailable(Instant now) {
            return status == Status.CREATING && now.isBefore(createdAt.plus(CREATION_WINDOW));
        }

        boolean freshAt(StripeConnectSettings settings, Instant now) {
            return connected() && status != Status.SYNC_ERROR && lastSyncedAt != null
                    && now.isBefore(lastSyncedAt.plus(settings.freshness()));
        }

        Summary summary(StripeConnectSettings settings, Instant now, boolean platformAvailable, boolean checkoutEnabled) {
            boolean fresh = platformAvailable && freshAt(settings, now);
            boolean usable = fresh && detailsSubmitted && !providerRestricted && requirements.pastDue() == 0;
            boolean paymentReady = usable && transfersActive && cardPaymentsActive && chargesEnabled;
            boolean payoutReady = usable && transfersActive && payoutsEnabled;
            boolean showOnboarding = connected()
                    && (!detailsSubmitted || requirements.currentlyDue() > 0 || requirements.pastDue() > 0);
            Status displayStatus = connected() && !platformAvailable ? Status.SYNC_ERROR : status;
            return new Summary(true, true, displayStatus, country, settings.supportedCountries(), detailsSubmitted,
                    paymentReady, payoutReady, requirements, lastSyncedAt, fresh,
                    new Actions(creationRetryAvailable(now), showOnboarding, connected(), connected() && detailsSubmitted),
                    checkoutEnabled, checkoutEnabled && paymentReady && settings.platformCountry().equals(country));
        }
    }

    static Summary initial(StripeConnectSettings settings, boolean checkoutEnabled) {
        return new Summary(settings.enabled(), true, Status.NOT_CONNECTED, null,
                settings.enabled() ? settings.supportedCountries() : List.of(), false, false, false,
                new Requirements(0, 0, 0), null, false,
                new Actions(settings.enabled(), false, false, false), checkoutEnabled, false);
    }
}
