package com.creatorhub.billing.payment;

import com.creatorhub.billing.subscription.SubscriptionLifecycle;
import com.creatorhub.shared.exception.ApiProblem;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

@Service
public class RecurringBillingReconciliation {
    private final SubscriptionLifecycle lifecycle;
    private final RecurringInvoiceStore invoices;
    private final RecurringInvoiceStripe stripe;
    private final PaymentStore checkouts;
    private final Clock clock;

    RecurringBillingReconciliation(SubscriptionLifecycle lifecycle, RecurringInvoiceStore invoices,
                                    RecurringInvoiceStripe stripe, PaymentStore checkouts, Clock clock) {
        this.lifecycle = lifecycle;
        this.invoices = invoices;
        this.stripe = stripe;
        this.checkouts = checkouts;
        this.clock = clock;
    }

    String event(PaymentStore.Attempt checkout, PaymentEvidence.Event event) {
        var known = invoices.membership(checkout).orElseThrow(PaymentProblems::unavailable);
        if (event.subscriptionHint() != null && !known.providerId().equals(event.subscriptionHint())) {
            throw PaymentProblems.mismatch();
        }
        ApiProblem syncFailure = null;
        try {
            lifecycle.reconcile(known.id());
        } catch (ApiProblem problem) {
            syncFailure = problem;
        }
        var synced = invoices.membership(checkout).orElseThrow(PaymentProblems::unavailable);
        if (event.type().startsWith("invoice.")) {
            observe(synced, event.objectId(), event.type(), syncFailure == null);
        } else if (syncFailure == null && synced.latestInvoice() != null) {
            observe(synced, synced.latestInvoice(), null, true);
        }
        if (syncFailure != null) {
            throw syncFailure;
        }
        return "PROCESSED";
    }

    String adjustment(PaymentEvidence.Event event) {
        var matches = invoices.adjustmentTargets(event.objectId());
        if (matches.isEmpty()) {
            return "IGNORED";
        }
        if (matches.size() != 1) {
            throw PaymentProblems.mismatch();
        }
        var target = matches.getFirst();
        var checkout = checkouts.find(target.checkout()).orElseThrow(PaymentProblems::unavailable);
        var membership = invoices.membership(checkout).orElseThrow(PaymentProblems::unavailable);
        observe(membership, target.invoice(), event.type(), true);
        return "PROCESSED";
    }

    void sweep(UUID checkoutId) {
        var checkout = checkouts.find(checkoutId).orElseThrow(PaymentProblems::notFound);
        var known = invoices.membership(checkout).orElseThrow(PaymentProblems::notFound);
        lifecycle.reconcile(known.id());
        var synced = invoices.membership(checkout).orElseThrow(PaymentProblems::notFound);
        var candidates = new LinkedHashSet<>(invoices.invoicesToCheck(synced, 2));
        candidates.addAll(invoices.coveringInvoices(synced, clock.instant()));
        if (synced.latestInvoice() != null) {
            candidates.add(synced.latestInvoice());
        }
        stripe.recentInvoices(synced).stream().filter(id -> !invoices.recorded(synced, id)).forEach(candidates::add);
        var failures = new ArrayList<ApiProblem>();
        for (String id : candidates) {
            try {
                observe(synced, id, null, true);
            } catch (ApiProblem problem) {
                failures.add(problem);
            }
        }
        if (!failures.isEmpty()) {
            throw failures.getFirst();
        }
    }

    /** The caller must own the already synchronized checkout. */
    public void refreshLatestInvoice(UUID checkoutId) {
        var checkout = checkouts.find(checkoutId).orElseThrow(PaymentProblems::notFound);
        var membership = invoices.membership(checkout).orElseThrow(PaymentProblems::notFound);
        if (membership.latestInvoice() != null) {
            observe(membership, membership.latestInvoice(), null, true);
        }
    }

    private void observe(RecurringInvoiceStore.Membership membership, String invoiceId, String eventType,
                         boolean coverageEligible) {
        Instant observedAt = clock.instant();
        try {
            var evidence = stripe.read(membership, invoiceId, eventType);
            invoices.reconcile(membership, evidence, observedAt, coverageEligible);
            if (evidence.retry() != null) {
                throw evidence.retry();
            }
            if (PaymentEvidence.Event.isAdjustment(eventType) && (evidence.proof() == null
                    || evidence.proof().validity() == FinancialValidity.UNKNOWN
                    || (("transfer.reversed".equals(eventType) || "charge.refunded".equals(eventType))
                        && evidence.proof().validity() == FinancialValidity.VALID))) {
                throw PaymentProblems.unavailable();
            }
        } catch (DataIntegrityViolationException conflict) {
            invoices.flagConflict(membership, invoiceId, observedAt);
            throw PaymentProblems.mismatch();
        } catch (ApiProblem problem) {
            if (PaymentProblems.mismatch().code().equals(problem.code())) {
                invoices.flagConflict(membership, invoiceId, observedAt);
            }
            throw problem;
        }
    }
}
