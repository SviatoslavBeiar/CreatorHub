package com.creatorhub.billing.subscription;

import com.creatorhub.billing.checkout.CheckoutStripeClient;
import com.stripe.StripeClient;
import com.stripe.exception.StripeException;
import com.stripe.model.Invoice;
import com.stripe.model.Subscription;
import com.stripe.model.SubscriptionItem;
import com.stripe.model.billingportal.Configuration;
import com.stripe.net.RequestOptions;
import com.stripe.param.InvoiceListParams;
import com.stripe.param.SubscriptionUpdateParams;
import com.stripe.param.billingportal.SessionCreateParams;
import java.net.URI;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import static com.creatorhub.billing.subscription.SubscriptionModels.*;

@Component
class SubscriptionProvider {
    private static final Logger LOG = LoggerFactory.getLogger(SubscriptionProvider.class);
    private final CheckoutStripeClient clients;
    private final Semaphore slots = new Semaphore(4);

    SubscriptionProvider(CheckoutStripeClient clients) {
        this.clients = clients;
    }

    ProviderState read(Binding binding) {
        return call(client -> snapshot(binding, client.v1().subscriptions().retrieve(binding.providerId())));
    }

    void setCancellation(Binding binding, boolean cancel, UUID operation) {
        call(client -> {
            client.v1().subscriptions().update(binding.providerId(), SubscriptionUpdateParams.builder()
                    .setCancelAtPeriodEnd(cancel).setProrationBehavior(SubscriptionUpdateParams.ProrationBehavior.NONE).build(),
                    RequestOptions.builder().setIdempotencyKey("creatorhub-subscription:" + operation).build());
            return null;
        });
    }

    boolean canReleasePurchase(Binding binding, ProviderState state) {
        if (!state.terminal() || !"CONFIRMED".equals(binding.initialPaymentStatus()) || state.latestInvoice() == null) {
            return false;
        }
        return call(client -> {
            Invoice latest = client.v1().invoices().retrieve(state.latestInvoice());
            var parent = latest.getParent();
            if (!state.latestInvoice().equals(latest.getId()) || !Boolean.FALSE.equals(latest.getLivemode())
                    || !binding.customer().equals(latest.getCustomer()) || parent == null
                    || parent.getSubscriptionDetails() == null
                    || !binding.providerId().equals(parent.getSubscriptionDetails().getSubscription())
                    || !Long.valueOf(0).equals(latest.getAmountRemaining())
                    || !java.util.Set.of("paid", "void", "uncollectible").contains(Objects.toString(latest.getStatus(), ""))) {
                return false;
            }
            return !hasInvoices(client, binding, InvoiceListParams.Status.OPEN)
                    && !hasInvoices(client, binding, InvoiceListParams.Status.DRAFT);
        });
    }

    String portal(String customerId, String configId, String returnUrl) {
        return call(client -> {
            var configuration = client.v1().billingPortal().configurations().retrieve(configId);
            if (!portalFeatures(configId, configuration)) {
                throw SubscriptionProblem.portalUnavailable();
            }
            var session = client.v1().billingPortal().sessions().create(SessionCreateParams.builder()
                    .setCustomer(customerId).setConfiguration(configId).setReturnUrl(returnUrl).build());
            if (!Boolean.FALSE.equals(session.getLivemode()) || !configId.equals(session.getConfiguration())
                    || !customerId.equals(session.getCustomer()) || !returnUrl.equals(session.getReturnUrl())) {
                throw SubscriptionProblem.portalUnavailable();
            }
            return validatePortalUrl(session.getUrl());
        });
    }

    private static boolean hasInvoices(StripeClient client, Binding binding, InvoiceListParams.Status status) throws StripeException {
        var invoices = client.v1().invoices().list(InvoiceListParams.builder().setSubscription(binding.providerId())
                .setCustomer(binding.customer()).setStatus(status).setLimit(1L).build());
        return invoices.getData() == null || !invoices.getData().isEmpty() || Boolean.TRUE.equals(invoices.getHasMore());
    }

    static ProviderState snapshot(Binding binding, Subscription subscription) {
        var transfer = subscription.getTransferData();
        var items = subscription.getItems();
        var status = Objects.toString(subscription.getStatus(), "");
        var fee = subscription.getApplicationFeePercent();
        if (!binding.providerId().equals(subscription.getId()) || !Boolean.FALSE.equals(subscription.getLivemode())
                || !binding.customer().equals(subscription.getCustomer()) || !binding.currency().equalsIgnoreCase(subscription.getCurrency())
                || subscription.getMetadata() == null || !binding.checkout().toString().equals(subscription.getMetadata().get("creatorhub_checkout_id"))
                || transfer == null || !binding.destination().equals(transfer.getDestination()) || transfer.getAmountPercent() != null
                || (fee == null ? binding.fee().signum() != 0 : binding.fee().compareTo(fee) != 0)
                || !"charge_automatically".equals(subscription.getCollectionMethod()) || !STATES.contains(status)
                || items == null || Boolean.TRUE.equals(items.getHasMore()) || items.getData() == null || items.getData().size() != 1) {
            throw SubscriptionProblem.mismatch();
        }
        SubscriptionItem item = items.getData().getFirst();
        var price = item.getPrice();
        String interval = "MONTHLY".equals(binding.interval()) ? "month" : "year";
        if (item.getId() == null || !item.getId().matches("si_[A-Za-z0-9_]{1,125}")
                || binding.itemId() != null && !binding.itemId().equals(item.getId())
                || !Long.valueOf(1).equals(item.getQuantity()) || price == null || !binding.price().equals(price.getId())
                || !Boolean.FALSE.equals(price.getLivemode()) || !Long.valueOf(binding.amountMinor()).equals(price.getUnitAmount())
                || !binding.currency().equalsIgnoreCase(price.getCurrency()) || price.getRecurring() == null
                || !interval.equals(price.getRecurring().getInterval()) || !Long.valueOf(1).equals(price.getRecurring().getIntervalCount())) {
            throw SubscriptionProblem.mismatch();
        }
        Instant start = instant(item.getCurrentPeriodStart());
        Instant end = instant(item.getCurrentPeriodEnd());
        if ((start == null) != (end == null) || (start != null && !start.isBefore(end))) {
            throw SubscriptionProblem.mismatch();
        }
        String latestInvoice = subscription.getLatestInvoice();
        if (latestInvoice != null && !latestInvoice.matches("in_[A-Za-z0-9_]{1,125}")) {
            throw SubscriptionProblem.mismatch();
        }
        boolean atPeriodEnd = Boolean.TRUE.equals(subscription.getCancelAtPeriodEnd());
        Instant cancelAt = instant(subscription.getCancelAt());
        return new ProviderState(status, item.getId(), instant(subscription.getStartDate()), start, end, atPeriodEnd, cancelAt,
                instant(subscription.getCanceledAt()), instant(subscription.getEndedAt()), latestInvoice,
                subscription.getSchedule() != null || (cancelAt != null && !atPeriodEnd), subscription.getTestClock() != null);
    }

    static boolean portalFeatures(String config, Configuration value) {
        var features = value.getFeatures();
        return config.equals(value.getId()) && Boolean.TRUE.equals(value.getActive()) && Boolean.FALSE.equals(value.getLivemode())
                && features != null && features.getPaymentMethodUpdate() != null
                && Boolean.TRUE.equals(features.getPaymentMethodUpdate().getEnabled())
                && features.getInvoiceHistory() != null && Boolean.TRUE.equals(features.getInvoiceHistory().getEnabled())
                && (features.getSubscriptionUpdate() == null || Boolean.FALSE.equals(features.getSubscriptionUpdate().getEnabled()))
                && (features.getSubscriptionCancel() == null || Boolean.FALSE.equals(features.getSubscriptionCancel().getEnabled()))
                && (features.getSubscriptionPause() == null || Boolean.FALSE.equals(features.getSubscriptionPause().getEnabled()))
                && (features.getCustomerUpdate() == null || Boolean.FALSE.equals(features.getCustomerUpdate().getEnabled()));
    }

    static String validatePortalUrl(String value) {
        try {
            if (value != null && value.length() <= 4096) {
                URI url = URI.create(value);
                String query = url.getRawQuery();
                if ("https".equals(url.getScheme()) && "billing.stripe.com".equals(url.getHost()) && url.getPort() == -1
                        && url.getRawUserInfo() == null && "/p/session".equals(url.getRawPath()) && url.getRawFragment() == null
                        && query != null && query.matches("secret=test_[A-Za-z0-9_-]+")) {
                    return url.toASCIIString();
                }
            }
        } catch (IllegalArgumentException ignored) {
            // Return one error without exposing an untrusted URL.
        }
        throw SubscriptionProblem.portalUnavailable();
    }

    private <T> T call(StripeWork<T> work) {
        if (!slots.tryAcquire()) {
            throw SubscriptionProblem.busy();
        }
        try {
            return work.run(clients.client());
        } catch (StripeException failure) {
            LOG.warn("Stripe subscription request failed (status={})", failure.getStatusCode());
            if (Integer.valueOf(429).equals(failure.getStatusCode())) {
                throw SubscriptionProblem.busy();
            }
            throw SubscriptionProblem.unavailable();
        } finally {
            slots.release();
        }
    }

    private static Instant instant(Long seconds) {
        if (seconds == null) {
            return null;
        }
        if (seconds <= 0 || seconds > 253402300799L) {
            throw SubscriptionProblem.mismatch();
        }
        return Instant.ofEpochSecond(seconds);
    }

    private interface StripeWork<T> {
        T run(StripeClient client) throws StripeException;
    }
}
