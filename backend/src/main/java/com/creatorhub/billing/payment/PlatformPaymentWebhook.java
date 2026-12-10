package com.creatorhub.billing.payment;

import com.creatorhub.billing.checkout.StripeCheckoutSettings;
import com.creatorhub.billing.connect.StripeConnectSettings;
import com.creatorhub.shared.exception.ApiProblem;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.net.Webhook;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

@RestController
class PlatformPaymentWebhook {
    private static final int MAX_BYTES = 64 * 1024;
    private static final Pattern HEADER = Pattern.compile("[A-Za-z0-9_]+=[A-Za-z0-9_-]+(?:,[A-Za-z0-9_]+=[A-Za-z0-9_-]+)*");
    private static final Pattern RESERVED_ID = Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final Set<String> TYPES = Set.of("checkout.session.completed", "checkout.session.expired",
            "checkout.session.async_payment_succeeded", "checkout.session.async_payment_failed", "invoice.created",
            "invoice.finalized", "invoice.paid", "invoice.payment_succeeded", "invoice.payment_failed",
            "invoice.payment_action_required", "invoice.voided", "invoice.marked_uncollectible",
            "customer.subscription.created", "customer.subscription.updated", "customer.subscription.deleted",
            "customer.subscription.paused", "customer.subscription.resumed");
    private final StripeCheckoutSettings config;
    private final StripeConnectSettings connect;
    private final PlatformPaymentInbox inbox;
    private final Clock clock;
    private final ObjectReader json;
    private final Semaphore slots = new Semaphore(3);

    PlatformPaymentWebhook(StripeCheckoutSettings config, StripeConnectSettings connect,
                           PlatformPaymentInbox inbox, Clock clock, ObjectMapper json) {
        this.config = config;
        this.connect = connect;
        this.inbox = inbox;
        this.clock = clock;
        this.json = json.reader().with(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    @PostMapping(path = "/api/v1/webhooks/stripe/platform", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> receive(HttpServletRequest request, @RequestHeader(name = "Stripe-Signature", required = false) String signature) {
        if (!config.enabled() || !connect.enabled()) {
            throw PaymentProblems.unavailable();
        }
        validateTimestamp(signature);
        if (!slots.tryAcquire()) {
            throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "stripe_webhook_busy", "The billing event can be retried.", Duration.ofSeconds(2));
        }
        try {
            String body = rawBody(request);
            try {
                Webhook.Signature.verifyHeader(body, signature, config.platformWebhookSecret(), Webhook.DEFAULT_TOLERANCE, clock);
            } catch (IllegalArgumentException | SignatureVerificationException error) {
                throw invalidSignature();
            }
            PaymentEvidence.Event event = parse(body);
            if (event != null) {
                inbox.handle(connect.platformAccountId(), event);
            }
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        } finally {
            slots.release();
        }
    }

    private void validateTimestamp(String signature) {
        if (signature == null || signature.length() > 1024 || !HEADER.matcher(signature).matches()) {
            throw invalidSignature();
        }
        long timestamp = 0;
        for (String part : signature.split(",")) {
            if (part.startsWith("t=")) {
                String value = part.substring(2);
                if (timestamp != 0 || !value.matches("[1-9][0-9]{0,11}")) {
                    throw invalidSignature();
                }
                timestamp = Long.parseLong(value);
            }
        }
        long now = clock.instant().getEpochSecond();
        if (timestamp < now - Webhook.DEFAULT_TOLERANCE || timestamp > now + Webhook.DEFAULT_TOLERANCE) {
            throw invalidSignature();
        }
    }

    private static String rawBody(HttpServletRequest request) {
        if (request.getContentLengthLong() > MAX_BYTES) {
            throw tooLarge();
        }
        try {
            byte[] body = request.getInputStream().readNBytes(MAX_BYTES + 1);
            if (body.length > MAX_BYTES) {
                throw tooLarge();
            }
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
        } catch (IOException error) {
            throw invalidEvent();
        }
    }

    private PaymentEvidence.Event parse(String body) {
        JsonNode event;
        try {
            event = json.readTree(body);
        } catch (JacksonException error) {
            throw invalidEvent();
        }
        if (event == null || !event.isObject() || !"event".equals(text(event, "object"))
                || !id(text(event, "id"), "evt") || !event.path("livemode").isBoolean() || event.path("livemode").booleanValue()
                || !event.path("created").isIntegralNumber() || !event.path("created").canConvertToLong()
                || event.path("created").longValue() <= 0 || !platformContext(event, "account") || !platformContext(event, "context")) {
            throw invalidEvent();
        }
        String type = text(event, "type");
        if (type.isEmpty() || type.length() > 64) {
            throw invalidEvent();
        }
        boolean adjustment = PaymentEvidence.Event.isAdjustment(type);
        if (!TYPES.contains(type) && !adjustment) {
            return null;
        }
        JsonNode object = event.path("data").path("object");
        String objectId = text(object, "id");
        if (object.path("livemode").isBoolean() && object.path("livemode").booleanValue()) {
            throw invalidEvent();
        }
        if (adjustment) {
            return adjustment(event, type, object, objectId);
        }
        String hint = text(object.path("metadata"), InitialPaymentStripe.CHECKOUT_METADATA);
        String subscription = null;
        boolean initialInvoice = false;
        if (type.startsWith("checkout.session.")) {
            if (!"checkout.session".equals(text(object, "object")) || !id(objectId, "cs_test")) {
                throw invalidEvent();
            }
            String reference = text(object, "client_reference_id");
            if (!hint.isEmpty() && !hint.equals(reference)) {
                throw invalidEvent();
            }
            subscription = nullableId(text(object, "subscription"), "sub");
        } else if (type.startsWith("invoice.")) {
            if (!"invoice".equals(text(object, "object")) || !id(objectId, "in")) {
                throw invalidEvent();
            }
            JsonNode details = object.path("parent").path("subscription_details");
            String meta = text(details.path("metadata"), InitialPaymentStripe.CHECKOUT_METADATA);
            hint = meta.isEmpty() ? hint : meta;
            String linked = text(details, "subscription");
            subscription = nullableId(linked.isEmpty() ? text(object, "subscription") : linked, "sub");
            initialInvoice = "subscription_create".equals(text(object, "billing_reason"));
        } else {
            if (!"subscription".equals(text(object, "object")) || !id(objectId, "sub")) {
                throw invalidEvent();
            }
            subscription = objectId;
        }
        UUID checkout = RESERVED_ID.matcher(hint).matches() ? UUID.fromString(hint) : null;
        return new PaymentEvidence.Event(text(event, "id"), type, objectId, checkout, subscription, initialInvoice);
    }

    private static PaymentEvidence.Event adjustment(JsonNode event, String type, JsonNode object, String objectId) {
        String identity = switch (type) {
            case "charge.refunded" -> {
                if (!"charge".equals(text(object, "object")) || !id(objectId, "ch")) throw invalidEvent();
                yield objectId;
            }
            case "transfer.reversed" -> {
                if (!"transfer".equals(text(object, "object")) || !id(objectId, "tr")) throw invalidEvent();
                yield objectId;
            }
            default -> {
                String charge = text(object, "charge");
                if (!"dispute".equals(text(object, "object")) || !id(objectId, "dp") || !id(charge, "ch")) {
                    throw invalidEvent();
                }
                yield charge;
            }
        };
        return new PaymentEvidence.Event(text(event, "id"), type, identity, null, null, false);
    }

    private boolean platformContext(JsonNode event, String key) {
        JsonNode field = event.path(key);
        return field.isMissingNode() || field.isNull()
                || field.isString() && connect.platformAccountId().equals(field.stringValue());
    }

    private static String text(JsonNode node, String name) {
        JsonNode value = node.path(name);
        if (value.isMissingNode() || value.isNull()) {
            return "";
        }
        if (!value.isString()) {
            throw invalidEvent();
        }
        return value.stringValue();
    }

    private static boolean id(String value, String prefix) {
        return value.length() <= 128 && value.matches(prefix + "_[A-Za-z0-9_]+");
    }

    private static String nullableId(String value, String prefix) {
        if (value.isEmpty()) {
            return null;
        }
        if (!id(value, prefix)) {
            throw invalidEvent();
        }
        return value;
    }

    private static ApiProblem invalidSignature() {
        return new ApiProblem(HttpStatus.BAD_REQUEST, "stripe_signature_invalid", "The Stripe signature is invalid.");
    }

    private static ApiProblem invalidEvent() {
        return new ApiProblem(HttpStatus.BAD_REQUEST, "stripe_event_invalid", "The Stripe event is invalid.");
    }

    private static ApiProblem tooLarge() {
        return new ApiProblem(HttpStatus.CONTENT_TOO_LARGE, "stripe_event_too_large", "The Stripe event exceeds 64 KiB.");
    }
}
