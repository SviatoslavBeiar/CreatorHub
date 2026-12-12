package com.creatorhub.billing.payment;

import com.creatorhub.billing.checkout.CheckoutStripeClient;
import com.stripe.StripeClient;
import com.stripe.exception.StripeException;
import com.stripe.model.Charge;
import com.stripe.model.Invoice;
import com.stripe.model.InvoicePayment;
import com.stripe.model.LineItem;
import com.stripe.model.PaymentIntent;
import com.stripe.model.Price;
import com.stripe.model.Subscription;
import com.stripe.model.SubscriptionItem;
import com.stripe.model.Transfer;
import com.stripe.model.checkout.Session;
import com.stripe.param.InvoiceListParams;
import com.stripe.param.InvoicePaymentListParams;
import com.stripe.param.checkout.SessionLineItemListParams;
import com.stripe.param.checkout.SessionListParams;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
class InitialPaymentStripe {
    static final String CHECKOUT_METADATA = "creatorhub_checkout_id";
    private static final Logger LOG = LoggerFactory.getLogger(InitialPaymentStripe.class);
    private static final Pattern SESSION_ID = Pattern.compile("cs_test_[a-zA-Z0-9_]{1,120}");
    private static final Set<String> SUBSCRIPTION_STATES = Set.of("active", "incomplete", "incomplete_expired",
            "trialing", "past_due", "unpaid", "canceled", "paused");
    private final CheckoutStripeClient clients;
    private final Semaphore requests = new Semaphore(4);

    InitialPaymentStripe(CheckoutStripeClient clients) {
        this.clients = clients;
    }

    Optional<PaymentEvidence> read(PaymentStore.Attempt attempt, String sessionHint, String subscriptionHint) {
        if (attempt.customer() == null || attempt.price() == null) {
            return Optional.empty();
        }
        if (!requests.tryAcquire()) {
            throw PaymentProblems.unavailable();
        }
        try {
            StripeClient client = clients.client();
            String knownSession = attempt.sessionId() == null ? sessionHint : attempt.sessionId();
            Session session = knownSession == null ? recoverSession(client, attempt, subscriptionHint)
                    : client.v1().checkout().sessions().retrieve(knownSession);
            if (session == null) {
                return Optional.empty();
            }
            if (knownSession != null) {
                require(knownSession.equals(session.getId()));
            }
            return Optional.of(verify(client, attempt, session));
        } catch (StripeException error) {
            String requestId = error.getRequestId();
            LOG.warn("Initial Stripe payment read failed (status={}, request_id={})", error.getStatusCode(),
                    requestId != null && requestId.matches("req_[A-Za-z0-9]{1,80}") ? requestId : "-");
            throw PaymentProblems.unavailable();
        } finally {
            requests.release();
        }
    }

    private static Session recoverSession(StripeClient client, PaymentStore.Attempt attempt, String subscriptionHint)
            throws StripeException {
        var params = SessionListParams.builder().setCustomer(attempt.customer()).setLimit(100L);
        if (subscriptionHint != null) {
            params.setSubscription(subscriptionHint);
        }
        var results = client.v1().checkout().sessions().list(params.build());
        List<Session> matches = results.getData().stream().filter(session -> identifies(session, attempt.id())).toList();
        require(matches.size() <= 1);
        if (matches.isEmpty() && Boolean.TRUE.equals(results.getHasMore())) {
            throw PaymentProblems.unavailable();
        }
        return matches.isEmpty() ? null : matches.getFirst();
    }

    private static PaymentEvidence verify(StripeClient client, PaymentStore.Attempt attempt, Session session)
            throws StripeException {
        require(SESSION_ID.matcher(Objects.toString(session.getId(), "")).matches()
                && identifies(session, attempt.id()) && Boolean.FALSE.equals(session.getLivemode())
                && "subscription".equals(session.getMode()) && attempt.customer().equals(session.getCustomer())
                && amount(session.getAmountSubtotal(), attempt.amount()) && amount(session.getAmountTotal(), attempt.amount())
                && currency(session.getCurrency(), attempt.currency()) && session.getExpiresAt() != null);
        var items = client.v1().checkout().sessions().lineItems().list(session.getId(),
                SessionLineItemListParams.builder().setLimit(2L).build());
        require(!Boolean.TRUE.equals(items.getHasMore()) && items.getData().size() == 1);
        LineItem item = items.getData().getFirst();
        require(amount(item.getQuantity(), 1) && price(attempt, item.getPrice())
                && amount(item.getAmountSubtotal(), attempt.amount()) && amount(item.getAmountTotal(), attempt.amount())
                && currency(item.getCurrency(), attempt.currency()));
        Instant expires = Instant.ofEpochSecond(session.getExpiresAt());
        if ("open".equals(session.getStatus()) || "expired".equals(session.getStatus())) {
            require("unpaid".equals(session.getPaymentStatus()) && session.getSubscription() == null);
            return new PaymentEvidence(session.getId(), "open".equals(session.getStatus()) ? "OPEN" : "EXPIRED", expires, null, null);
        }
        require("complete".equals(session.getStatus()) && !"no_payment_required".equals(session.getPaymentStatus()));
        if (session.getSubscription() == null) {
            return new PaymentEvidence(session.getId(), "PROCESSING", expires, null, null);
        }
        Subscription subscription = client.v1().subscriptions().retrieve(session.getSubscription());
        validateSubscription(attempt, session, subscription);
        var subscriptionIdentity = new PaymentEvidence.Subscription(subscription.getId(), subscription.getStatus());
        Invoice invoice = initialInvoice(client, session, subscription);
        if (invoice == null) {
            return new PaymentEvidence(session.getId(), "PROCESSING", expires, subscriptionIdentity, null);
        }
        validateInvoice(attempt, subscription, invoice);
        if (!"paid".equals(invoice.getStatus()) || !"paid".equals(session.getPaymentStatus())) {
            // Only a void initial invoice and an irreversibly ended subscription release the reservation.
            boolean ended = Set.of("canceled", "incomplete_expired").contains(subscription.getStatus())
                    && "void".equals(invoice.getStatus()) && "unpaid".equals(session.getPaymentStatus())
                    && amount(invoice.getAmountPaid(), 0);
            return new PaymentEvidence(session.getId(), ended ? "FAILED" : "PROCESSING", expires, subscriptionIdentity, null);
        }
        PaymentEvidence.Payment payment = validatePayment(client, attempt, invoice);
        return new PaymentEvidence(session.getId(), "PAYMENT_CONFIRMED", expires, subscriptionIdentity, payment,
                subscription.getTestClock() != null || invoice.getTestClock() != null);
    }

    private static void validateSubscription(PaymentStore.Attempt attempt, Session session, Subscription subscription) {
        require(Boolean.FALSE.equals(subscription.getLivemode()) && session.getSubscription().equals(subscription.getId())
                && attempt.customer().equals(subscription.getCustomer()) && currency(subscription.getCurrency(), attempt.currency())
                && identifies(subscription, attempt.id()) && subscription.getTransferData() != null
                && attempt.destination().equals(subscription.getTransferData().getDestination())
                && (subscription.getApplicationFeePercent() == null ? attempt.feePercent().signum() == 0
                        : attempt.feePercent().compareTo(subscription.getApplicationFeePercent()) == 0)
                && subscription.getStatus() != null && SUBSCRIPTION_STATES.contains(subscription.getStatus())
                && subscription.getItems() != null && !Boolean.TRUE.equals(subscription.getItems().getHasMore())
                && subscription.getItems().getData().size() == 1);
        SubscriptionItem item = subscription.getItems().getData().getFirst();
        require(amount(item.getQuantity(), 1) && price(attempt, item.getPrice()));
    }

    private static Invoice initialInvoice(StripeClient client, Session session, Subscription subscription) throws StripeException {
        if (session.getInvoice() != null) {
            Invoice value = client.v1().invoices().retrieve(session.getInvoice());
            require(session.getInvoice().equals(value.getId()));
            return value;
        }
        var invoices = client.v1().invoices().list(InvoiceListParams.builder().setSubscription(subscription.getId())
                .setLimit(100L).build());
        List<Invoice> initial = invoices.getData().stream().filter(value -> "subscription_create".equals(value.getBillingReason())).toList();
        require(initial.size() <= 1);
        if (initial.isEmpty() && Boolean.TRUE.equals(invoices.getHasMore())) {
            throw PaymentProblems.unavailable();
        }
        return initial.isEmpty() ? null : initial.getFirst();
    }

    private static void validateInvoice(PaymentStore.Attempt attempt, Subscription subscription, Invoice invoice) {
        var parent = invoice.getParent();
        require(Boolean.FALSE.equals(invoice.getLivemode()) && "subscription_create".equals(invoice.getBillingReason())
                && parent != null && parent.getSubscriptionDetails() != null
                && subscription.getId().equals(parent.getSubscriptionDetails().getSubscription())
                && attempt.customer().equals(invoice.getCustomer()) && currency(invoice.getCurrency(), attempt.currency())
                && amount(invoice.getTotal(), attempt.amount()));
    }

    private static PaymentEvidence.Payment validatePayment(StripeClient client, PaymentStore.Attempt attempt, Invoice invoice)
            throws StripeException {
        return verifyPayment(client, attempt, invoice, false).payment();
    }

    static VerifiedPayment verifyPayment(StripeClient client, PaymentStore.Attempt attempt, Invoice invoice)
            throws StripeException {
        return verifyPayment(client, attempt, invoice, true);
    }

    private static VerifiedPayment verifyPayment(StripeClient client, PaymentStore.Attempt attempt, Invoice invoice,
                                                  boolean readFinancialValidity) throws StripeException {
        require(amount(invoice.getAmountPaid(), attempt.amount()) && amount(invoice.getAmountRemaining(), 0));
        var payments = client.v1().invoicePayments().list(InvoicePaymentListParams.builder().setInvoice(invoice.getId())
                .setLimit(20L).build());
        require(!Boolean.TRUE.equals(payments.getHasMore()));
        List<InvoicePayment> paid = payments.getData().stream().filter(value -> "paid".equals(value.getStatus())).toList();
        if (paid.isEmpty()) {
            // An invoice and its payment details can become visible in separate provider reads.
            throw PaymentProblems.unavailable();
        }
        require(paid.size() == 1);
        InvoicePayment payment = paid.getFirst();
        require(Boolean.FALSE.equals(payment.getLivemode()) && invoice.getId().equals(payment.getInvoice())
                && amount(payment.getAmountPaid(), attempt.amount()) && currency(payment.getCurrency(), attempt.currency())
                && payment.getPayment() != null && "payment_intent".equals(payment.getPayment().getType())
                && payment.getPayment().getPaymentIntent() != null);
        PaymentIntent intent = client.v1().paymentIntents().retrieve(payment.getPayment().getPaymentIntent());
        require(Boolean.FALSE.equals(intent.getLivemode()) && "succeeded".equals(intent.getStatus())
                && payment.getPayment().getPaymentIntent().equals(intent.getId()) && attempt.customer().equals(intent.getCustomer())
                && amount(intent.getAmountReceived(), attempt.amount()) && currency(intent.getCurrency(), attempt.currency())
                && intent.getLatestCharge() != null);
        Charge charge = client.v1().charges().retrieve(intent.getLatestCharge());
        require(Boolean.FALSE.equals(charge.getLivemode()) && Boolean.TRUE.equals(charge.getPaid())
                && Boolean.TRUE.equals(charge.getCaptured()) && intent.getLatestCharge().equals(charge.getId())
                && intent.getId().equals(charge.getPaymentIntent()) && attempt.customer().equals(charge.getCustomer())
                && amount(charge.getAmountCaptured(), attempt.amount()) && currency(charge.getCurrency(), attempt.currency()));
        Transfer transfer = null;
        if (charge.getTransfer() != null) {
            transfer = client.v1().transfers().retrieve(charge.getTransfer());
            require(Boolean.FALSE.equals(transfer.getLivemode()) && charge.getTransfer().equals(transfer.getId())
                    && attempt.destination().equals(transfer.getDestination()) && charge.getId().equals(transfer.getSourceTransaction()));
        }
        Long fee = charge.getApplicationFeeAmount();
        if (charge.getApplicationFee() != null) {
            var applicationFee = client.v1().applicationFees().retrieve(charge.getApplicationFee());
            require(Boolean.FALSE.equals(applicationFee.getLivemode()) && charge.getApplicationFee().equals(applicationFee.getId())
                    && attempt.destination().equals(applicationFee.getAccount())
                    && (charge.getId().equals(applicationFee.getOriginatingTransaction())
                        || applicationFee.getOriginatingTransaction() == null && charge.getId().equals(applicationFee.getCharge())));
            fee = feeInPresentmentCurrency(attempt.currency(), fee, applicationFee.getCurrency(), applicationFee.getAmount());
        }
        require(fee == null || feeMatches(attempt.amount(), attempt.feePercent(), fee));
        Long paidAt = payment.getStatusTransitions() == null ? null : payment.getStatusTransitions().getPaidAt();
        if (paidAt == null && invoice.getStatusTransitions() != null) {
            paidAt = invoice.getStatusTransitions().getPaidAt();
        }
        require(paidAt != null && paidAt > 0);
        var evidence = new PaymentEvidence.Payment(invoice.getId(), payment.getId(), intent.getId(), charge.getId(),
                charge.getTransfer(), charge.getApplicationFee(), fee, Instant.ofEpochSecond(paidAt));
        return new VerifiedPayment(evidence, readFinancialValidity
                ? StripePaymentValidity.observe(client, charge, transfer, attempt.amount()) : FinancialValidity.UNKNOWN);
    }

    record VerifiedPayment(PaymentEvidence.Payment payment, FinancialValidity validity) { }

    static Long feeInPresentmentCurrency(String currency, Long chargeFee, String feeCurrency, Long settlementFee) {
        require(settlementFee != null && settlementFee >= 0);
        if (currency(feeCurrency, currency)) return settlementFee;
        // The linked fee can be in PLN settlement units. The Charge amount, when provided, is in USD.
        require("USD".equals(currency) && "pln".equals(feeCurrency));
        return chargeFee;
    }

    private static boolean price(PaymentStore.Attempt attempt, Price value) {
        return value != null && attempt.price().equals(value.getId()) && Boolean.FALSE.equals(value.getLivemode())
                && amount(value.getUnitAmount(), attempt.amount()) && currency(value.getCurrency(), attempt.currency())
                && value.getRecurring() != null && amount(value.getRecurring().getIntervalCount(), 1)
                && ("MONTHLY".equals(attempt.interval()) ? "month" : "year").equals(value.getRecurring().getInterval());
    }

    private static boolean identifies(Session session, UUID checkout) {
        return checkout.toString().equals(session.getClientReferenceId()) && session.getMetadata() != null
                && checkout.toString().equals(session.getMetadata().get(CHECKOUT_METADATA));
    }

    private static boolean identifies(Subscription subscription, UUID checkout) {
        return subscription.getMetadata() != null && checkout.toString().equals(subscription.getMetadata().get(CHECKOUT_METADATA));
    }

    private static boolean currency(String provider, String local) {
        return provider != null && local.equals(provider.toUpperCase(Locale.ROOT));
    }

    private static boolean amount(Long provider, long expected) {
        return provider != null && provider == expected;
    }

    static boolean feeMatches(long amount, BigDecimal percent, long fee) {
        BigDecimal exactMinor = percent.movePointLeft(2).multiply(BigDecimal.valueOf(amount));
        return fee >= 0 && fee <= amount && exactMinor.subtract(BigDecimal.valueOf(fee)).abs().compareTo(BigDecimal.ONE) < 0;
    }

    private static void require(boolean valid) {
        if (!valid) {
            throw PaymentProblems.mismatch();
        }
    }
}
