package com.creatorhub.billing.payment;

import com.creatorhub.billing.checkout.StripeCheckoutSettings;
import com.creatorhub.shared.exception.ApiProblem;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class BillingReconciliation {
    private final PaymentStore store;
    private final InitialPaymentStripe stripe;
    private final RecurringBillingReconciliation recurring;
    private final StripeCheckoutSettings config;
    private final Clock clock;
    private final TransactionTemplate writes;

    BillingReconciliation(PaymentStore store, InitialPaymentStripe stripe, RecurringBillingReconciliation recurring, StripeCheckoutSettings config,
                          Clock clock, PlatformTransactionManager transactions) {
        this.store = store;
        this.stripe = stripe;
        this.recurring = recurring;
        this.config = config;
        this.clock = clock;
        this.writes = new TransactionTemplate(transactions);
    }

    /** The caller resolves the authenticated checkout owner before invoking this operation. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void refresh(UUID checkoutId) {
        requireEnabled();
        var attempt = store.find(checkoutId).orElseThrow(PaymentProblems::notFound);
        if (!"PAYMENT_CONFIRMED".equals(attempt.status())) {
            reconcile(attempt, null, null, null);
        }
    }

    /** Process only signed platform events with a local mapping; no event grants access. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public String processPlatformEvent(PaymentEvidence.Event event) {
        requireEnabled();
        if (PaymentEvidence.Event.isAdjustment(event.type())) {
            return recurring.adjustment(event);
        }
        Optional<PaymentStore.Attempt> resolved = event.checkoutHint() != null ? store.find(event.checkoutHint()) : Optional.empty();
        if (resolved.isEmpty() && event.checkout()) {
            resolved = store.findSession(event.objectId());
        }
        if (resolved.isEmpty() && event.subscriptionHint() != null) {
            resolved = store.findSubscription(event.subscriptionHint());
        }
        if (resolved.isEmpty() && event.checkoutHint() != null) {
            // Metadata with a local ID can arrive ahead of a local visibility boundary.
            throw PaymentProblems.unavailable();
        }
        if (resolved.isEmpty()) {
            return "IGNORED";
        }
        PaymentStore.Attempt attempt = resolved.get();
        String invoiceHint = event.initialInvoice() && "invoice.paid".equals(event.type()) ? event.objectId() : null;
        if ("PAYMENT_CONFIRMED".equals(attempt.status()) || "FAILED".equals(attempt.status()) && !event.checkout()) {
            if (invoiceHint != null && !store.confirmedInvoice(attempt.id(), invoiceHint)) {
                throw PaymentProblems.mismatch();
            }
            return event.checkout() ? "PROCESSED" : recurring.event(attempt, event);
        }
        Optional<PaymentEvidence> result = reconcile(attempt, event.checkout() ? event.objectId() : null,
                event.subscriptionHint(), invoiceHint);
        if (result.isEmpty()) {
            throw PaymentProblems.unavailable();
        }
        PaymentEvidence evidence = result.get();
        if (("invoice.paid".equals(event.type()) || "checkout.session.completed".equals(event.type())
                || "checkout.session.async_payment_succeeded".equals(event.type())) && evidence.payment() == null) {
            throw PaymentProblems.unavailable();
        }
        if ("checkout.session.expired".equals(event.type()) && "OPEN".equals(evidence.status())
                || event.subscriptionHint() != null && !event.checkout() && evidence.subscription() == null) {
            throw PaymentProblems.unavailable();
        }
        if (!event.checkout() && evidence.subscription() != null) {
            return recurring.event(attempt, event);
        }
        return "PROCESSED";
    }

    private Optional<PaymentEvidence> reconcile(PaymentStore.Attempt attempt, String sessionHint, String subscriptionHint,
                                                 String invoiceHint) {
        Instant observedAt = clock.instant();
        try {
            if (sessionHint != null && attempt.sessionId() != null && !attempt.sessionId().equals(sessionHint)) {
                throw PaymentProblems.mismatch();
            }
            Optional<PaymentEvidence> result = stripe.read(attempt, sessionHint, subscriptionHint);
            if (result.isEmpty()) {
                return Optional.empty();
            }
            PaymentEvidence evidence = result.get();
            if (subscriptionHint != null && evidence.subscription() != null
                    && !subscriptionHint.equals(evidence.subscription().id())) {
                throw PaymentProblems.mismatch();
            }
            if (invoiceHint != null && evidence.payment() != null && !invoiceHint.equals(evidence.payment().invoiceId())) {
                throw PaymentProblems.mismatch();
            }
            writes.executeWithoutResult(status -> store.reconcile(attempt, evidence, observedAt));
            return result;
        } catch (DataIntegrityViolationException conflict) {
            flag(attempt);
            throw PaymentProblems.mismatch();
        } catch (ApiProblem problem) {
            if ("billing_reconciliation_required".equals(problem.code())) {
                flag(attempt);
            }
            throw problem;
        }
    }

    private void flag(PaymentStore.Attempt attempt) {
        writes.executeWithoutResult(status -> store.flagMismatch(attempt, clock.instant()));
    }

    private void requireEnabled() {
        if (!config.enabled()) {
            throw PaymentProblems.unavailable();
        }
    }
}
