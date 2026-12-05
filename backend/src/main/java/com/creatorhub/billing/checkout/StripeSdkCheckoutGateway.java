package com.creatorhub.billing.checkout;

import com.stripe.exception.StripeException;
import com.stripe.model.Price;
import com.stripe.model.Product;
import com.stripe.net.RequestOptions;
import com.stripe.param.CustomerCreateParams;
import com.stripe.param.PriceCreateParams;
import com.stripe.param.ProductCreateParams;
import com.stripe.param.ProductUpdateParams;
import com.stripe.param.checkout.SessionCreateParams;
import com.stripe.param.checkout.SessionListParams;
import com.stripe.param.checkout.SessionRetrieveParams;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
class StripeSdkCheckoutGateway implements StripeCheckoutGateway {
    private static final Logger LOG = LoggerFactory.getLogger(StripeSdkCheckoutGateway.class);
    private static final String CHECKOUT_ID = "creatorhub_checkout_id";
    private static final String OPERATION_ID = "creatorhub_operation_id";
    private static final RequestOptions READ_OPTIONS = RequestOptions.builder().setMaxNetworkRetries(1).build();
    private final CheckoutStripeClient stripe;
    private final Semaphore requests = new Semaphore(12);

    StripeSdkCheckoutGateway(CheckoutStripeClient stripe) { this.stripe = stripe; }

    @Override public String product(UUID operation, UUID tierId, String name, String existingId) {
        Product product = invoke("product", () -> {
            var products = stripe.client().v1().products();
            if (existingId != null) return products.retrieve(existingId, READ_OPTIONS);
            return products.create(ProductCreateParams.builder().setName(name)
                    .putMetadata(OPERATION_ID, operation.toString()).putMetadata("creatorhub_tier_id", tierId.toString()).build(),
                    mutation("product", operation));
        });
        if (!Boolean.FALSE.equals(product.getLivemode()) || !Boolean.TRUE.equals(product.getActive())
                || !metadataMatches(product.getMetadata(), OPERATION_ID, operation)
                || !metadataMatches(product.getMetadata(), "creatorhub_tier_id", tierId)
                || existingId != null && !existingId.equals(product.getId())) throw CheckoutProblems.reconciliation();
        if (existingId != null && !name.equals(product.getName())) renameProduct(existingId, name);
        return product.getId();
    }

    @Override public void renameProduct(String productId, String name) {
        Product updated = invoke("product_name", () -> stripe.client().v1().products()
                .update(productId, ProductUpdateParams.builder().setName(name).build()));
        if (!productId.equals(updated.getId()) || !Boolean.FALSE.equals(updated.getLivemode()) || !name.equals(updated.getName())) {
            throw CheckoutProblems.reconciliation();
        }
    }

    @Override public String price(UUID operation, UUID priceId, String productId, long amountMinor, String currency,
                                  String interval, String existingId) {
        String stripeCurrency = currency.toLowerCase(Locale.ROOT);
        var stripeInterval = "MONTHLY".equals(interval) ? PriceCreateParams.Recurring.Interval.MONTH : PriceCreateParams.Recurring.Interval.YEAR;
        Price price = invoke("price", () -> {
            var prices = stripe.client().v1().prices();
            if (existingId != null) return prices.retrieve(existingId, READ_OPTIONS);
            return prices.create(PriceCreateParams.builder().setProduct(productId).setCurrency(stripeCurrency)
                    .setUnitAmount(amountMinor).setBillingScheme(PriceCreateParams.BillingScheme.PER_UNIT)
                    .setRecurring(PriceCreateParams.Recurring.builder().setInterval(stripeInterval).setIntervalCount(1L)
                            .setUsageType(PriceCreateParams.Recurring.UsageType.LICENSED).build())
                    .putMetadata(OPERATION_ID, operation.toString()).putMetadata("creatorhub_price_id", priceId.toString()).build(),
                    mutation("price", operation));
        });
        var recurring = price.getRecurring();
        if (!Boolean.FALSE.equals(price.getLivemode()) || !Boolean.TRUE.equals(price.getActive())
                || !metadataMatches(price.getMetadata(), OPERATION_ID, operation)
                || !metadataMatches(price.getMetadata(), "creatorhub_price_id", priceId)
                || !productId.equals(price.getProduct()) || !stripeCurrency.equals(price.getCurrency())
                || !Long.valueOf(amountMinor).equals(price.getUnitAmount()) || !"per_unit".equals(price.getBillingScheme())
                || !"recurring".equals(price.getType()) || recurring == null || !Long.valueOf(1).equals(recurring.getIntervalCount())
                || !stripeInterval.name().toLowerCase(Locale.ROOT).equals(recurring.getInterval())
                || !"licensed".equals(recurring.getUsageType()) || recurring.getTrialPeriodDays() != null
                || existingId != null && !existingId.equals(price.getId())) throw CheckoutProblems.reconciliation();
        return price.getId();
    }

    @Override public String customer(UUID operation, UUID subscriberId) {
        var customer = invoke("customer", () -> stripe.client().v1().customers().create(CustomerCreateParams.builder()
                .putMetadata(OPERATION_ID, operation.toString()).putMetadata("creatorhub_subscriber_id", subscriberId.toString()).build(),
                mutation("customer", operation)));
        if (!Boolean.FALSE.equals(customer.getLivemode()) || Boolean.TRUE.equals(customer.getDeleted())
                || !metadataMatches(customer.getMetadata(), OPERATION_ID, operation)
                || !metadataMatches(customer.getMetadata(), "creatorhub_subscriber_id", subscriberId)) {
            throw CheckoutProblems.reconciliation();
        }
        return customer.getId();
    }

    @Override public Session createSession(SessionRequest request) {
        var subscription = SessionCreateParams.SubscriptionData.builder().setApplicationFeePercent(request.fee())
                .putMetadata(CHECKOUT_ID, request.checkoutId().toString())
                .setTransferData(SessionCreateParams.SubscriptionData.TransferData.builder()
                        .setDestination(request.destination()).build()).build();
        var parameters = SessionCreateParams.builder().setMode(SessionCreateParams.Mode.SUBSCRIPTION)
                .setCustomer(request.customer()).setSuccessUrl(request.successUrl()).setCancelUrl(request.cancelUrl())
                .setClientReferenceId(request.checkoutId().toString()).putMetadata(CHECKOUT_ID, request.checkoutId().toString())
                .setExpiresAt(request.expiresAt().getEpochSecond()).setSubscriptionData(subscription)
                .addLineItem(SessionCreateParams.LineItem.builder().setPrice(request.price()).setQuantity(1L).build())
                .addAllowedPaymentMethodType(SessionCreateParams.AllowedPaymentMethodType.CARD).setAllowPromotionCodes(false)
                .addExpand("line_items")
                .setAdaptivePricing(SessionCreateParams.AdaptivePricing.builder().setEnabled(false).build())
                .setAutomaticTax(SessionCreateParams.AutomaticTax.builder().setEnabled(false).build()).build();
        return sessionFrom(invoke("checkout_create", () -> stripe.client().v1().checkout().sessions()
                .create(parameters, mutation("checkout", request.checkoutId()))));
    }

    @Override public Session session(String sessionId) {
        return sessionFrom(invoke("checkout_retrieve", () -> stripe.client().v1().checkout().sessions().retrieve(sessionId,
                SessionRetrieveParams.builder().addExpand("line_items").build(), READ_OPTIONS)));
    }

    @Override public Optional<Session> findSession(UUID checkoutId, String customerId, Instant startedAt) {
        var listed = SessionListParams.builder().setCustomer(customerId).setLimit(100L)
                .setCreated(SessionListParams.Created.builder().setGte(startedAt.minusSeconds(30).getEpochSecond()).build());
        Session match = null;
        for (int page = 0; page < 5; page++) {
            var sessions = invoke("checkout_recover", () -> stripe.client().v1().checkout().sessions().list(listed.build(), READ_OPTIONS));
            for (var session : sessions.getData()) {
                if (checkoutId.toString().equals(session.getClientReferenceId()) || metadataMatches(session.getMetadata(), CHECKOUT_ID, checkoutId)) {
                    if (match != null) throw CheckoutProblems.reconciliation();
                    match = session(session.getId());
                }
            }
            if (!Boolean.TRUE.equals(sessions.getHasMore())) return Optional.ofNullable(match);
            if (sessions.getData().isEmpty()) break;
            listed.setStartingAfter(sessions.getData().getLast().getId());
        }
        throw CheckoutProblems.reconciliation();
    }

    @Override public void expire(String sessionId, UUID checkoutId) {
        invoke("checkout_expire", () -> stripe.client().v1().checkout().sessions().expire(sessionId, mutation("expire", checkoutId)));
    }

    private static Session sessionFrom(com.stripe.model.checkout.Session session) {
        var lines = session.getLineItems();
        var line = lines != null && !Boolean.TRUE.equals(lines.getHasMore()) && lines.getData().size() == 1
                ? lines.getData().getFirst() : null;
        return new Session(session.getId(), !Boolean.FALSE.equals(session.getLivemode()), session.getMode(),
                session.getStatus(), session.getPaymentStatus(), session.getCustomer(), session.getClientReferenceId(),
                session.getMetadata() == null ? null : session.getMetadata().get(CHECKOUT_ID),
                session.getAmountTotal(), session.getCurrency(), session.getExpiresAt() == null ? null : Instant.ofEpochSecond(session.getExpiresAt()),
                session.getUrl(), line == null || line.getPrice() == null ? null : line.getPrice().getId(),
                line == null ? null : line.getQuantity());
    }

    private static boolean metadataMatches(Map<String, String> metadata, String key, UUID id) {
        return metadata != null && id.toString().equals(metadata.get(key));
    }

    private static RequestOptions mutation(String name, UUID id) {
        return RequestOptions.builder().setIdempotencyKey("creatorhub-" + name + ":" + id).setMaxNetworkRetries(1).build();
    }

    private <T> T invoke(String operation, StripeCall<T> callable) {
        if (!requests.tryAcquire()) throw CheckoutProblems.busy(Duration.ofSeconds(2));
        try {
            return callable.execute();
        } catch (StripeException error) {
            String requestId = error.getRequestId();
            LOG.warn("Stripe checkout request failed (operation={}, status={}, request_id={})", operation,
                    error.getStatusCode(), requestId != null && requestId.matches("req_[A-Za-z0-9]{1,80}") ? requestId : "-");
            throw CheckoutProblems.unavailable();
        } finally {
            requests.release();
        }
    }

    @FunctionalInterface private interface StripeCall<T> { T execute() throws StripeException; }
}
