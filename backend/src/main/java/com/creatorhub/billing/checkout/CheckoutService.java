package com.creatorhub.billing.checkout;

import com.creatorhub.auth.AuthSessions;
import com.creatorhub.billing.connect.CheckoutDestination;
import com.creatorhub.billing.connect.StripeConnectSettings;
import com.creatorhub.billing.payment.BillingReconciliation;
import com.creatorhub.shared.exception.ApiProblem;
import com.creatorhub.user.UserAccounts;
import com.creatorhub.user.UserStatus;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static com.creatorhub.billing.checkout.CheckoutModels.*;
import static com.creatorhub.billing.checkout.StripeCheckoutGateway.Session;

@Service
class CheckoutService {
    private static final Duration REFRESH_COOLDOWN = Duration.ofSeconds(10);
    private static final Duration MIN_PROVIDER_TTL = Duration.ofMinutes(30);

    private final CheckoutStorage storage;
    private final CheckoutCatalog catalog;
    private final StripeCheckoutGateway stripe;
    private final BillingReconciliation reconciliation;
    private final CheckoutDestination destinations;
    private final StripeCheckoutSettings settings;
    private final StripeConnectSettings identity;
    private final UserAccounts users;
    private final AuthSessions sessions;
    private final Clock clock;
    private final TransactionTemplate transactions;

    CheckoutService(CheckoutStorage storage, CheckoutCatalog catalog, StripeCheckoutGateway stripe,
                    BillingReconciliation reconciliation, CheckoutDestination destinations,
                    StripeCheckoutSettings settings, StripeConnectSettings identity, UserAccounts users,
                    AuthSessions sessions, Clock clock, PlatformTransactionManager transactions) {
        this.storage = storage;
        this.catalog = catalog;
        this.stripe = stripe;
        this.reconciliation = reconciliation;
        this.destinations = destinations;
        this.settings = settings;
        this.identity = identity;
        this.users = users;
        this.sessions = sessions;
        this.clock = clock;
        this.transactions = new TransactionTemplate(transactions);
    }

    View start(Jwt jwt, UUID priceId) {
        requireEnabled();
        UUID user = userId(jwt);
        Offer quoted = eligibleOffer(user, priceId);
        String destination = destinations.require(quoted.creatorId());
        Attempt attempt = transactions.execute(status -> {
            lockBuyer(jwt);
            Offer latest = eligibleOffer(user, priceId);
            return storage.active(user, latest.creatorId()).map(existing -> {
                if (!latest.priceId().equals(existing.tierPriceId()) || !destination.equals(existing.destination())
                        || "PAYMENT_CONFIRMED".equals(existing.status())) throw CheckoutProblems.incompatible();
                return existing;
            }).orElseGet(() -> {
                if (storage.hasActivePurchaseInOtherCurrency(user, latest.currency())) throw CheckoutProblems.currencyConflict();
                return storage.reserve(user, latest, destination, settings.platformFeePercent(), clock.instant(),
                        settings.successBase(identity), settings.cancelBase(identity));
            });
        });
        return hosted(jwt, attempt);
    }

    View read(Jwt jwt, UUID checkout) {
        return owned(jwt, checkout).view(null);
    }

    View resume(Jwt jwt, UUID checkout) {
        requireEnabled();
        Attempt attempt = owned(jwt, checkout);
        if (attempt.terminal()) return attempt.view(null);
        try {
            eligibleOffer(attempt.subscriberId(), attempt.tierPriceId());
            validateDestination(attempt);
        } catch (ApiProblem failure) {
            if ("billing_price_unavailable".equals(failure.code()) || "checkout_destination_unavailable".equals(failure.code())) {
                // Retired offers cannot be reused. Release the purchase only after Stripe confirms expiration.
                expire(jwt, checkout);
            }
            throw failure;
        }
        return hosted(jwt, attempt);
    }

    View refresh(Jwt jwt, UUID checkout) {
        Attempt attempt = claim(jwt, checkout, false);
        if (attempt.terminal() || attempt.providerCreateStartedAt() == null) return attempt.view(null);
        requireEnabled();
        if (attempt.session() == null && recover(attempt).isEmpty()) return owned(jwt, checkout).view(null);
        reconciliation.refresh(checkout);
        return owned(jwt, checkout).view(null);
    }

    View expire(Jwt jwt, UUID checkout) {
        Attempt attempt = claim(jwt, checkout, true);
        if (attempt.terminal() || attempt.providerCreateStartedAt() == null) return owned(jwt, checkout).view(null);
        requireEnabled();
        Session session = attempt.session() == null ? recover(attempt).orElseThrow(CheckoutProblems::reconciliation)
                : stripe.session(attempt.session());
        validateSession(attempt, session);
        if ("open".equals(session.status())) {
            try {
                stripe.expire(session.id(), attempt.id());
            } catch (ApiProblem failure) {
                // The provider may have completed payment or expired the checkout while processing this request.
                reconciliation.refresh(checkout);
                Attempt current = owned(jwt, checkout);
                if (current.terminal() || "PROCESSING".equals(current.status())) return current.view(null);
                throw failure;
            }
        }
        reconciliation.refresh(checkout);
        return owned(jwt, checkout).view(null);
    }

    private View hosted(Jwt jwt, Attempt attempt) {
        if (attempt.terminal() || "PROCESSING".equals(attempt.status())) return attempt.view(null);
        if ("REQUIRES_RECONCILIATION".equals(attempt.status()) && attempt.session() != null) {
            throw CheckoutProblems.reconciliation();
        }
        Session remote;
        if (attempt.session() != null) {
            remote = stripe.session(attempt.session());
        } else if (attempt.providerCreateStartedAt() != null) {
            remote = recover(attempt).orElse(null);
            if (remote == null) {
                verifyCreationWindow(attempt);
                validateDestination(attempt);
                verifyStillEligible(jwt, attempt);
                remote = stripe.createSession(sessionRequest(attempt));
            }
        } else {
            Offer offer = eligibleOffer(attempt.subscriberId(), attempt.tierPriceId());
            String price = catalog.price(offer);
            String customer = catalog.customer(attempt.subscriberId());
            validateDestination(attempt);
            Attempt initial = attempt;
            attempt = transactions.execute(status -> {
                lockBuyer(jwt);
                eligibleOffer(initial.subscriberId(), initial.tierPriceId());
                Attempt active = storage.owned(initial.subscriberId(), initial.id(), true).orElseThrow(CheckoutProblems::missing);
                if (active.terminal() || active.providerCreateStartedAt() != null) return active;
                Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
                return storage.prepare(active, customer, price, now, now.plus(settings.sessionTtl()));
            });
            if (attempt.terminal()) return attempt.view(null);
            if (attempt.session() != null) return hosted(jwt, attempt);
            verifyCreationWindow(attempt);
            remote = stripe.createSession(sessionRequest(attempt));
        }
        validateSession(attempt, remote);
        attach(attempt, remote);
        if (!"open".equals(remote.status()) || !clock.instant().isBefore(remote.expiresAt())) {
            reconciliation.refresh(attempt.id());
            return owned(jwt, attempt.id()).view(null);
        }
        verifyStillEligible(jwt, attempt);
        Attempt latest = owned(jwt, attempt.id());
        if (!"OPEN".equals(latest.status()) || !remote.id().equals(latest.session())) return latest.view(null);
        return latest.view(hostedUrl(remote.url(), remote.id()));
    }

    private Optional<Session> recover(Attempt attempt) {
        Optional<Session> found = stripe.findSession(attempt.id(), attempt.customer(), attempt.providerCreateStartedAt());
        found.ifPresent(session -> {
            validateSession(attempt, session);
            attach(attempt, session);
        });
        return found;
    }

    private void attach(Attempt attempt, Session session) {
        if (attempt.session() == null) {
            storage.attach(attempt, session.id(), "open".equals(session.status()) ? "OPEN" : "PROCESSING", clock.instant());
        }
    }

    private void verifyCreationWindow(Attempt attempt) {
        Instant now = clock.instant();
        if (!"CREATING".equals(attempt.status()) || !now.isBefore(attempt.providerCreateStartedAt().plus(CheckoutCatalog.REPLAY_WINDOW))
                || !now.plus(MIN_PROVIDER_TTL).isBefore(attempt.expiresAt())) {
            storage.unresolved(attempt, now);
            throw CheckoutProblems.reconciliation();
        }
    }

    private Attempt claim(Jwt jwt, UUID checkout, boolean expireBeforeStripe) {
        return transactions.execute(status -> {
            lockBuyer(jwt);
            Attempt attempt = storage.owned(userId(jwt), checkout, true).orElseThrow(CheckoutProblems::missing);
            if (attempt.terminal()) return attempt;
            Instant now = clock.instant();
            if (attempt.providerCreateStartedAt() == null && expireBeforeStripe) {
                storage.terminateBeforeStripe(attempt, now);
                return attempt;
            }
            if (!expireBeforeStripe && attempt.lastRefreshAt() != null && now.isBefore(attempt.lastRefreshAt().plus(REFRESH_COOLDOWN))) {
                throw CheckoutProblems.busy(Duration.between(now, attempt.lastRefreshAt().plus(REFRESH_COOLDOWN)));
            }
            if (!expireBeforeStripe) storage.claimRefresh(attempt, now);
            return attempt;
        });
    }

    private void validateSession(Attempt attempt, Session session) {
        String expected = attempt.id().toString();
        if (session.id() == null || !session.id().matches("cs_test_[A-Za-z0-9_]{1,120}") || session.livemode()
                || !"subscription".equals(session.mode()) || !expected.equals(session.clientReferenceId())
                || !expected.equals(session.checkoutMetadataId()) || !attempt.customer().equals(session.customer())
                || !attempt.price().equals(session.priceId()) || !Long.valueOf(1).equals(session.quantity())
                || !Long.valueOf(attempt.amountMinor()).equals(session.amountTotal())
                || !attempt.currency().toLowerCase(Locale.ROOT).equals(session.currency())
                || !attempt.expiresAt().equals(session.expiresAt())
                || attempt.session() != null && !attempt.session().equals(session.id())
                || !"open".equals(session.status()) && !"complete".equals(session.status()) && !"expired".equals(session.status())
                || "open".equals(session.status()) && !"unpaid".equals(session.paymentStatus())) {
            storage.unresolved(attempt, clock.instant());
            throw CheckoutProblems.reconciliation();
        }
    }

    private static StripeCheckoutGateway.SessionRequest sessionRequest(Attempt attempt) {
        return new StripeCheckoutGateway.SessionRequest(attempt.id(), attempt.customer(), attempt.price(), attempt.destination(),
                attempt.fee(), attempt.expiresAt(), attempt.successUrl(), attempt.cancelUrl());
    }

    private static String hostedUrl(String value, String sessionId) {
        if (value == null || value.length() > 8192) throw CheckoutProblems.reconciliation();
        try {
            URI uri = URI.create(value);
            String path = uri.getRawPath();
            if ("https".equals(uri.getScheme()) && "checkout.stripe.com".equals(uri.getHost()) && uri.getPort() == -1
                    && uri.getRawUserInfo() == null
                    && (("/c/pay/" + sessionId).equals(path) || ("/g/pay/" + sessionId).equals(path))) {
                return uri.toASCIIString();
            }
        } catch (IllegalArgumentException ignored) {
            // Return a normalized service error without exposing a provider URL.
        }
        throw CheckoutProblems.reconciliation();
    }

    private void requireEnabled() {
        if (!settings.enabled()) throw CheckoutProblems.disabled();
    }

    private void validateDestination(Attempt attempt) {
        if (!attempt.destination().equals(destinations.require(attempt.creatorId()))) throw CheckoutProblems.reconciliation();
    }

    private void verifyStillEligible(Jwt jwt, Attempt attempt) {
        transactions.executeWithoutResult(status -> {
            lockBuyer(jwt);
            eligibleOffer(attempt.subscriberId(), attempt.tierPriceId());
        });
    }

    private Offer eligibleOffer(UUID buyer, UUID price) {
        Offer offer = storage.offer(price, clock.instant()).orElseThrow(CheckoutProblems::priceUnavailable);
        if (offer.creatorUserId().equals(buyer)) throw CheckoutProblems.selfPurchase();
        if (!offer.eligible() || !StripeCheckoutSettings.supports(offer.currency(), offer.amountMinor())) throw CheckoutProblems.priceUnavailable();
        return offer;
    }

    private Attempt owned(Jwt jwt, UUID checkout) {
        return storage.owned(userId(jwt), checkout, false).orElseThrow(CheckoutProblems::missing);
    }

    private void lockBuyer(Jwt jwt) {
        UUID buyer = userId(jwt);
        if (users.lock(buyer).filter(user -> user.status() == UserStatus.ACTIVE).isEmpty()
                || !sessions.active(buyer, UUID.fromString(jwt.getClaimAsString("sid")))) throw CheckoutProblems.invalidSession();
    }

    private static UUID userId(Jwt jwt) { return UUID.fromString(jwt.getSubject()); }
}
