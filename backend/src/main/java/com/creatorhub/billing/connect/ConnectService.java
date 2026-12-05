package com.creatorhub.billing.connect;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import com.creatorhub.billing.connect.ConnectModels.ConnectedAccount;
import com.creatorhub.billing.connect.ConnectModels.Status;
import com.creatorhub.billing.connect.ConnectModels.Summary;
import com.creatorhub.creator.CreatorProfileAccess;
import com.creatorhub.shared.exception.ApiProblem;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class ConnectService {
    private final ConnectStorage storage;
    private final StripeConnectGateway gateway;
    private final ConnectReconciliation reconciliation;
    private final CreatorProfileAccess creatorAccess;
    private final StripeConnectSettings settings;
    private final CheckoutDestination checkout;
    private final Clock clock;
    private final TransactionTemplate transaction;
    private final LinkRateLimit links = new LinkRateLimit();

    ConnectService(ConnectStorage storage, StripeConnectGateway gateway, ConnectReconciliation reconciliation,
                   CreatorProfileAccess creatorAccess, StripeConnectSettings settings, CheckoutDestination checkout, Clock clock,
                   PlatformTransactionManager transactions) {
        this.storage = storage;
        this.gateway = gateway;
        this.reconciliation = reconciliation;
        this.creatorAccess = creatorAccess;
        this.settings = settings;
        this.checkout = checkout;
        this.clock = clock;
        this.transaction = new TransactionTemplate(transactions);
    }

    Summary summary(Jwt jwt) {
        ConnectedAccount account = transaction.execute(status -> ownerAccount(jwt));
        return summarize(account);
    }

    Summary connect(Jwt jwt, String country) {
        ConnectedAccount existing = transaction.execute(status -> ownerAccount(jwt));
        requireEnabled();
        if (existing != null && !existing.country().equals(country)) {
            throw ConnectProblems.countryLocked();
        }
        if (!settings.supportedCountries().contains(country)) {
            throw ConnectProblems.unsupportedCountry();
        }
        gateway.verifyPlatform();
        ConnectedAccount reservation = transaction.execute(status -> {
            UUID creator = creatorAccess.lockOwner(jwt);
            Instant now = clock.instant();
            return storage.findOwner(creator).map(current -> reserveExisting(current, country, now))
                    .orElseGet(() -> storage.reserve(creator, country, now));
        });
        if (reservation.status() == Status.CREATING) {
            StripeConnectGateway.Account account = gateway.create(reservation.id(), reservation.country());
            reconciliation.validateIdentity(reservation, account);
            transaction.executeWithoutResult(status -> storage.attach(reservation, account, clock.instant()));
        }
        return summary(jwt);
    }

    Summary refresh(Jwt jwt) {
        ConnectedAccount attempt = transaction.execute(status -> {
            ConnectedAccount current = requireConnected(ownerAccount(jwt));
            Instant now = clock.instant();
            limitAttempt(current, now);
            return storage.beginAttempt(current, now);
        });
        reconciliation.synchronize(attempt);
        return summary(jwt);
    }

    String link(Jwt jwt, boolean dashboard) {
        ConnectedAccount account = requireConnected(transaction.execute(status -> ownerAccount(jwt)));
        if (dashboard && !account.detailsSubmitted()) {
            throw ConnectProblems.dashboardUnavailable();
        }
        links.check(account.id(), clock.instant());
        String url = dashboard ? gateway.dashboardLink(account.stripeAccountId()) : gateway.onboardingLink(account.stripeAccountId());
        // A suspension or revocation occurring during the provider call must prevent link disclosure.
        ConnectedAccount current = requireConnected(transaction.execute(status -> ownerAccount(jwt)));
        if (!current.id().equals(account.id())) {
            throw ConnectProblems.accountUnavailable();
        }
        return stripeUrl(url, dashboard);
    }

    private ConnectedAccount ownerAccount(Jwt jwt) {
        UUID creator = creatorAccess.lockOwner(jwt);
        return settings.enabled() ? storage.findOwner(creator).orElse(null) : null;
    }

    private Summary summarize(ConnectedAccount account) {
        if (account == null) {
            return ConnectModels.initial(settings, checkout.enabled());
        }
        boolean platformAvailable = true;
        if (account.connected()) {
            try {
                gateway.verifyPlatform();
            } catch (ApiProblem problem) {
                platformAvailable = false;
            }
        }
        return account.summary(settings, clock.instant(), platformAvailable, checkout.enabled());
    }

    private ConnectedAccount reserveExisting(ConnectedAccount account, String country, Instant now) {
        if (!account.country().equals(country)) {
            throw ConnectProblems.countryLocked();
        }
        if (account.status() == Status.DISCONNECTED) {
            throw ConnectProblems.accountUnavailable();
        }
        if (account.status() != Status.CREATING) {
            return account;
        }
        if (!account.creationRetryAvailable(now)) {
            throw ConnectProblems.creationUncertain();
        }
        limitAttempt(account, now);
        return storage.beginAttempt(account, now);
    }

    private void limitAttempt(ConnectedAccount account, Instant now) {
        Instant last = account.lastSyncAttemptAt();
        if (last != null && now.isBefore(last.plus(settings.refreshInterval()))) {
            throw ConnectProblems.limited(Duration.between(now, last.plus(settings.refreshInterval())));
        }
    }

    private ConnectedAccount requireConnected(ConnectedAccount account) {
        requireEnabled();
        if (account == null || !account.connected()) {
            throw ConnectProblems.accountUnavailable();
        }
        return account;
    }

    private void requireEnabled() {
        if (!settings.enabled()) {
            throw ConnectProblems.disabled();
        }
    }

    private static String stripeUrl(String value, boolean dashboard) {
        if (value == null || value.length() > 4096) {
            throw ConnectProblems.unavailable();
        }
        try {
            URI uri = URI.create(value);
            String prefix = dashboard ? "/express/" : "/setup/";
            if ("https".equals(uri.getScheme()) && "connect.stripe.com".equals(uri.getHost())
                    && uri.getPort() == -1 && uri.getRawUserInfo() == null && uri.getRawFragment() == null
                    && uri.getRawPath().startsWith(prefix) && uri.normalize().equals(uri)) {
                return uri.toASCIIString();
            }
        } catch (IllegalArgumentException ignored) {
            // Return a normalized service error without exposing a provider URL.
        }
        throw ConnectProblems.unavailable();
    }

    private static final class LinkRateLimit {
        private final Map<UUID, Integer> requests = new HashMap<>();
        private long window = -1;

        synchronized void check(UUID accountId, Instant now) {
            long seconds = now.getEpochSecond();
            long currentWindow = seconds / 60;
            if (currentWindow != window) {
                requests.clear();
                window = currentWindow;
            }
            int previous = requests.getOrDefault(accountId, 0);
            if (previous >= 10 || previous == 0 && requests.size() >= 10_000) {
                throw ConnectProblems.limited(Duration.ofSeconds(60 - seconds % 60));
            }
            requests.put(accountId, previous + 1);
        }
    }
}
