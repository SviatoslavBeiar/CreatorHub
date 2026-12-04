package com.creatorhub.billing.connect;

import java.time.Clock;

import com.creatorhub.billing.connect.ConnectModels.ConnectedAccount;
import com.creatorhub.billing.connect.ConnectModels.Status;
import com.creatorhub.shared.exception.ApiProblem;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ConnectReconciliation {
    private final ConnectStorage storage;
    private final StripeConnectGateway gateway;
    private final StripeConnectSettings settings;
    private final Clock clock;
    private final TransactionTemplate transaction;

    ConnectReconciliation(ConnectStorage storage, StripeConnectGateway gateway, StripeConnectSettings settings,
                          Clock clock, PlatformTransactionManager transactions) {
        this.storage = storage;
        this.gateway = gateway;
        this.settings = settings;
        this.clock = clock;
        this.transaction = new TransactionTemplate(transactions);
    }

    /** Reconcile a verified Connect event. A signed event can update a mapping, but cannot create one. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public boolean reconcile(String accountId, boolean deauthorized) {
        if (!settings.enabled()) {
            throw ConnectProblems.disabled();
        }
        ConnectedAccount account = transaction.execute(status -> storage.findProvider(accountId).map(current -> {
            if (deauthorized && current.connected()) {
                storage.deauthorize(current, clock.instant());
            }
            return !deauthorized && current.connected() ? storage.beginAttempt(current, clock.instant()) : current;
        }).orElse(null));
        if (account == null) {
            return false;
        }
        if (!deauthorized && account.status() != Status.DISCONNECTED) {
            synchronize(account);
        }
        return true;
    }

    void synchronize(ConnectedAccount attempt) {
        boolean finalized;
        try {
            var observed = gateway.retrieve(attempt.stripeAccountId());
            observed.ifPresent(account -> validateIdentity(attempt, account));
            finalized = Boolean.TRUE.equals(transaction.execute(status -> {
                boolean applied = observed.isPresent() ? storage.synchronize(attempt, observed.get(), clock.instant())
                        : storage.markMissing(attempt, clock.instant());
                return applied || storage.findProvider(attempt.stripeAccountId())
                        .filter(current -> finalizedByAnotherAttempt(attempt, current)).isPresent();
            }));
        } catch (ApiProblem problem) {
            transaction.executeWithoutResult(status -> storage.markFailure(attempt, clock.instant()));
            throw problem;
        }
        if (!finalized) {
            throw ConnectProblems.unavailable();
        }
    }

    private static boolean finalizedByAnotherAttempt(ConnectedAccount attempt, ConnectedAccount current) {
        return current.status() == Status.DISCONNECTED || current.status() != Status.SYNC_ERROR
                && current.lastSyncedAt() != null && current.lastSyncedAt().isAfter(attempt.lastSyncAttemptAt());
    }

    void validateIdentity(ConnectedAccount mapping, StripeConnectGateway.Account account) {
        if (!StripeConnectSettings.accountId(account.id()) || settings.platformAccountId().equals(account.id())
                || !mapping.country().equals(account.country())
                || mapping.stripeAccountId() != null && !mapping.stripeAccountId().equals(account.id())
                || account.currentlyDue() < 0 || account.pastDue() < 0 || account.pendingVerification() < 0) {
            throw ConnectProblems.unavailable();
        }
    }
}
