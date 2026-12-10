package com.creatorhub.billing.payment;

import com.creatorhub.billing.checkout.CheckoutStripeClient;
import com.creatorhub.shared.exception.ApiProblem;
import com.stripe.exception.StripeException;
import com.stripe.model.Invoice;
import com.stripe.model.InvoiceLineItem;
import com.stripe.param.InvoiceLineItemListParams;
import com.stripe.param.InvoiceListParams;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
class RecurringInvoiceStripe {
    private static final Set<String> INVOICE_STATES = Set.of("draft", "open", "paid", "void", "uncollectible");
    private static final Set<String> COVERAGE_REASONS = Set.of("subscription_create", "subscription_cycle");
    private static final Logger LOG = LoggerFactory.getLogger(RecurringInvoiceStripe.class);
    private final CheckoutStripeClient clients;
    private final Semaphore requests = new Semaphore(4);

    RecurringInvoiceStripe(CheckoutStripeClient clients) {
        this.clients = clients;
    }

    List<String> recentInvoices(RecurringInvoiceStore.Membership membership) {
        if (!requests.tryAcquire()) {
            throw PaymentProblems.unavailable();
        }
        try {
            var client = clients.client();
            return client.v1().invoices().list(InvoiceListParams.builder().setSubscription(membership.providerId())
                    .setLimit(3L).build()).getData().stream().map(Invoice::getId)
                    .filter(id -> id != null && id.matches("in_[A-Za-z0-9_]{1,125}")).toList();
        } catch (StripeException error) {
            throw unavailable(error);
        } finally {
            requests.release();
        }
    }

    InvoiceObservation read(RecurringInvoiceStore.Membership membership, String invoiceId, String eventType) {
        if (!requests.tryAcquire()) {
            throw PaymentProblems.unavailable();
        }
        try {
            var client = clients.client();
            Invoice invoice = client.v1().invoices().retrieve(invoiceId);
            require(invoiceId.equals(invoice.getId()) && Boolean.FALSE.equals(invoice.getLivemode())
                    && subscriptionMatches(invoice, membership) && invoice.getStatus() != null
                    && INVOICE_STATES.contains(invoice.getStatus()) && invoice.getCurrency() != null
                    && invoice.getCurrency().matches("[a-z]{3}"));

            var attempt = membership.checkout();
            long due = nonnegative(invoice.getAmountDue());
            long paid = nonnegative(invoice.getAmountPaid());
            long remaining = nonnegative(invoice.getAmountRemaining());
            String reason = invoice.getBillingReason();
            boolean supportedReason = reason != null && COVERAGE_REASONS.contains(reason);
            var items = client.v1().invoices().lineItems().list(invoiceId,
                    InvoiceLineItemListParams.builder().setLimit(2L).build());
            ServicePeriod period = !Boolean.TRUE.equals(items.getHasMore()) && items.getData().size() == 1
                    ? servicePeriod(membership, items.getData().getFirst()) : null;
            boolean matches = supportedReason && period != null && "charge_automatically".equals(invoice.getCollectionMethod())
                    && attempt.currency().equalsIgnoreCase(invoice.getCurrency())
                    && due == attempt.amount() && Objects.equals(invoice.getTotal(), attempt.amount())
                    && !Boolean.TRUE.equals(invoice.getAutomaticTax() == null ? null : invoice.getAutomaticTax().getEnabled());

            String paymentState = Boolean.TRUE.equals(invoice.getAttempted()) && remaining > 0
                    && ("open".equals(invoice.getStatus()) || "uncollectible".equals(invoice.getStatus())) ? "FAILED" : "PENDING";
            InitialPaymentStripe.VerifiedPayment proof = null;
            ApiProblem retry = null;
            if ("paid".equals(invoice.getStatus())) {
                paymentState = "UNVERIFIED";
                if (matches && paid == attempt.amount() && remaining == 0) {
                    try {
                        proof = InitialPaymentStripe.verifyPayment(client, attempt, invoice);
                        paymentState = "PAID";
                    } catch (ApiProblem problem) {
                        // Keep authoritative invoice facts even when a supported charge cannot yet be verified.
                        retry = problem;
                    }
                } else {
                    retry = PaymentProblems.mismatch();
                }
            } else if (("invoice.payment_failed".equals(eventType) || "invoice.payment_action_required".equals(eventType))
                    && remaining > 0 && "open".equals(invoice.getStatus())) {
                paymentState = "FAILED";
            }
            return new InvoiceObservation(invoiceId, invoice.getStatus(), safeReason(reason), invoice.getCurrency(),
                    due, paid, remaining, paymentState, period, instant(invoice.getCreated()),
                    invoice.getStatusTransitions() == null ? null : instant(invoice.getStatusTransitions().getPaidAt()),
                    instant(invoice.getNextPaymentAttempt()), proof, retry, invoice.getTestClock() != null);
        } catch (StripeException error) {
            throw unavailable(error);
        } finally {
            requests.release();
        }
    }

    private static ApiProblem unavailable(StripeException error) {
        String requestId = error.getRequestId();
        LOG.warn("Stripe invoice read failed (status={}, request_id={})", error.getStatusCode(),
                requestId != null && requestId.matches("req_[A-Za-z0-9]{1,80}") ? requestId : "-");
        return PaymentProblems.unavailable();
    }

    private static boolean subscriptionMatches(Invoice invoice, RecurringInvoiceStore.Membership membership) {
        var parent = invoice.getParent();
        return membership.checkout().customer().equals(invoice.getCustomer()) && parent != null
                && parent.getSubscriptionDetails() != null
                && membership.providerId().equals(parent.getSubscriptionDetails().getSubscription());
    }

    static ServicePeriod servicePeriod(RecurringInvoiceStore.Membership membership, InvoiceLineItem line) {
        var parent = line.getParent();
        var details = parent == null ? null : parent.getSubscriptionItemDetails();
        var pricing = line.getPricing();
        var price = pricing == null ? null : pricing.getPriceDetails();
        var attempt = membership.checkout();
        if (membership.providerItemId() == null || details == null || !Boolean.FALSE.equals(details.getProration())
                || !membership.providerItemId().equals(details.getSubscriptionItem())
                || details.getSubscription() != null && !membership.providerId().equals(details.getSubscription())
                || price == null || !attempt.price().equals(price.getPrice()) || !Long.valueOf(1).equals(line.getQuantity())
                || !Long.valueOf(attempt.amount()).equals(line.getAmount()) || !attempt.currency().equalsIgnoreCase(line.getCurrency())
                || line.getPeriod() == null) {
            return null;
        }
        Instant start = instant(line.getPeriod().getStart());
        Instant end = instant(line.getPeriod().getEnd());
        return start != null && end != null && end.isAfter(start) ? new ServicePeriod(start, end) : null;
    }

    private static long nonnegative(Long amount) {
        require(amount != null && amount >= 0);
        return amount;
    }

    private static String safeReason(String value) {
        return value != null && value.matches("[a-z_]{1,64}") ? value : null;
    }

    private static Instant instant(Long seconds) {
        return seconds == null || seconds <= 0 ? null : Instant.ofEpochSecond(seconds);
    }

    private static void require(boolean valid) {
        if (!valid) {
            throw PaymentProblems.mismatch();
        }
    }

    record ServicePeriod(Instant start, Instant end) { }

    record InvoiceObservation(String id, String status, String reason, String currency, long due, long paid, long remaining,
                              String paymentState, ServicePeriod period, Instant createdAt, Instant paidAt,
                              Instant nextAttemptAt, InitialPaymentStripe.VerifiedPayment proof, ApiProblem retry,
                              Boolean providerTestClock) { }
}
