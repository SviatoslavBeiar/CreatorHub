package com.creatorhub.billing.subscription;

import com.creatorhub.billing.checkout.StripeCheckoutSettings;
import com.creatorhub.billing.connect.StripeConnectSettings;
import com.creatorhub.shared.exception.ApiProblem;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import static com.creatorhub.billing.subscription.SubscriptionModels.*;

@Service
public class SubscriptionLifecycle {
    private static final Duration MUTATION_REPLAY_WINDOW = Duration.ofHours(23);
    private static final Duration PORTAL_COOLDOWN = Duration.ofSeconds(15);
    private static final int PORTAL_RATE_LIMIT_ENTRIES = 1_000;
    private final SubscriptionStore store;
    private final SubscriptionProvider stripe;
    private final StripeConnectSettings identity;
    private final StripeCheckoutSettings config;
    private final String portalConfiguration;
    private final Clock clock;
    private final TransactionTemplate transactions;
    private final Map<UUID, Instant> portalAttempts = new HashMap<>();

    SubscriptionLifecycle(SubscriptionStore store, SubscriptionProvider stripe, StripeConnectSettings identity,
                          StripeCheckoutSettings config, Clock clock, PlatformTransactionManager transactions,
                          @Value("${creatorhub.stripe.billing-portal-configuration:}") String portalConfiguration) {
        this.store = store;
        this.stripe = stripe;
        this.identity = identity;
        this.config = config;
        this.portalConfiguration = portalConfiguration;
        this.clock = clock;
        this.transactions = new TransactionTemplate(transactions);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        if (!portalConfiguration.isBlank() && !portalConfiguration.matches("bpc_[A-Za-z0-9_]{1,120}")) {
            throw new IllegalStateException("Configure a dedicated Stripe Sandbox Billing Portal configuration ID.");
        }
    }

    Page<Entry> memberships(UUID owner, String creator, boolean blocking, int page, int size) {
        validatePage(page, size);
        if (creator != null && !creator.matches("[a-z0-9](?:[a-z0-9-]{0,62}[a-z0-9])?")) {
            throw SubscriptionProblem.badQuery();
        }
        return store.memberships(owner, creator, blocking, identity.platformAccountId(), config.enabled(), clock.instant(), page, size);
    }

    Entry membership(UUID owner, UUID id) {
        return store.membership(owner, id, identity.platformAccountId(), config.enabled(), clock.instant())
                .orElseThrow(SubscriptionProblem::missing);
    }

    Page<Invoice> invoices(UUID owner, UUID membershipId, int page, int size) {
        validatePage(page, size);
        membership(owner, membershipId);
        return store.invoices(membershipId, page, size);
    }

    String portal(UUID owner) {
        requireEnabled();
        if (portalConfiguration.isBlank()) {
            throw SubscriptionProblem.portalUnavailable();
        }
        String customer = store.customer(owner, identity.platformAccountId()).orElseThrow(SubscriptionProblem::missing);
        reservePortalAttempt(owner);
        return stripe.portal(customer, portalConfiguration, identity.frontendUrl() + "/settings/memberships/return");
    }

    Entry refresh(UUID owner, UUID membership) {
        membership(owner, membership);
        requireEnabled();
        observe(binding(membership), true, null);
        return membership(owner, membership);
    }

    Entry schedule(UUID owner, UUID membership, boolean cancel) {
        membership(owner, membership);
        requireEnabled();
        Binding binding = binding(membership);
        Operation operation = transactions.execute(status -> store.reserve(membership, cancel, clock.instant()));
        try {
            reconcileOperation(binding, operation);
        } catch (ApiProblem problem) {
            if (!"billing_membership_busy".equals(problem.code()) && !"billing_provider_unavailable".equals(problem.code())) {
                throw problem;
            }
            throw SubscriptionProblem.pendingMutation();
        }
        return membership(owner, membership);
    }

    /** Reconcile a previously mapped local subscription. Arrival order is deliberately irrelevant. */
    public void reconcile(UUID membership) {
        requireEnabled();
        observe(binding(membership), false, null);
    }

    /** Recover the original durable mutation without replacing its Stripe idempotency key. */
    public void recoverPending(UUID operationId) {
        requireEnabled();
        var claim = transactions.execute(status -> store.claim(operationId, clock.instant()));
        claim.ifPresent(operation -> reconcileOperation(binding(operation.membershipId()), operation));
    }

    private void reconcileOperation(Binding binding, Operation operation) {
        ProviderState before = observe(binding, false, operation.claimToken());
        if (!before.canChange()) {
            finish(operation, "REJECTED");
            throw SubscriptionProblem.transition();
        }
        if (before.matches(operation.desiredCancel())) {
            if (operation.firstClaim() && !operation.desiredCancel()) {
                finish(operation, "REJECTED");
                throw SubscriptionProblem.transition();
            }
            finish(operation, "APPLIED");
            return;
        }
        if (!clock.instant().isBefore(operation.createdAt().plus(MUTATION_REPLAY_WINDOW))) {
            throw SubscriptionProblem.mismatch();
        }
        stripe.setCancellation(binding, operation.desiredCancel(), operation.id());
        ProviderState after = observe(binding(binding.id()), false, operation.claimToken());
        if (!after.matches(operation.desiredCancel())) {
            throw SubscriptionProblem.mismatch();
        }
        finish(operation, "APPLIED");
    }

    private ProviderState observe(Binding binding, boolean cooldown, UUID mutationClaim) {
        UUID observation = store.startObservation(binding, clock.instant(), cooldown, mutationClaim);
        try {
            ProviderState state = stripe.read(binding);
            boolean release = stripe.canReleasePurchase(binding, state);
            boolean applied = Boolean.TRUE.equals(transactions.execute(status ->
                    store.apply(binding, state, observation, clock.instant(), release)));
            if (!applied) {
                throw SubscriptionProblem.busy();
            }
            return state;
        } catch (ApiProblem problem) {
            if ("billing_reconciliation_required".equals(problem.code())) {
                store.observationFailure(binding.id(), observation, "MISMATCH");
            } else if (!"billing_membership_busy".equals(problem.code())) {
                store.observationFailure(binding.id(), observation, "UNAVAILABLE");
            }
            throw problem;
        }
    }

    private Binding binding(UUID id) {
        return store.find(id, identity.platformAccountId()).orElseThrow(SubscriptionProblem::missing);
    }

    private void finish(Operation operation, String status) {
        store.finish(operation, status, clock.instant());
    }

    private synchronized void reservePortalAttempt(UUID owner) {
        Instant now = clock.instant();
        portalAttempts.values().removeIf(until -> !until.isAfter(now));
        if (portalAttempts.containsKey(owner) || portalAttempts.size() >= PORTAL_RATE_LIMIT_ENTRIES) {
            throw SubscriptionProblem.busy();
        }
        portalAttempts.put(owner, now.plus(PORTAL_COOLDOWN));
    }

    private void requireEnabled() {
        if (!config.enabled() || !identity.enabled()) {
            throw SubscriptionProblem.unavailable();
        }
    }

    private static void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > 100_000) {
            throw SubscriptionProblem.badQuery();
        }
    }
}
