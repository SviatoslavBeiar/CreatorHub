package com.creatorhub.billing.webhook;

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
class StripeConnectWebhook {
    private static final int MAX_BODY_BYTES = 64 * 1024;
    private static final long SIGNATURE_TOLERANCE = Webhook.DEFAULT_TOLERANCE;
    private static final Pattern SIGNATURE_FIELDS = Pattern.compile("[A-Za-z0-9_]+=[A-Za-z0-9_-]+(?:,[A-Za-z0-9_]+=[A-Za-z0-9_-]+)*");
    private static final Pattern TIMESTAMP = Pattern.compile("[0-9]{1,12}");
    private static final Pattern EVENT_ID = Pattern.compile("evt_[A-Za-z0-9_]{1,124}");
    private static final Pattern ACCOUNT_ID = Pattern.compile("acct_[A-Za-z0-9]{1,59}");

    private final StripeConnectSettings settings;
    private final StripeWebhookInbox inbox;
    private final ObjectReader json;
    private final Clock clock;
    private final Semaphore deliveries = new Semaphore(4);

    StripeConnectWebhook(StripeConnectSettings settings, StripeWebhookInbox inbox, ObjectMapper json, Clock clock) {
        this.settings = settings;
        this.inbox = inbox;
        this.json = json.reader().with(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.clock = clock;
    }

    @PostMapping(path = "/api/v1/webhooks/stripe/connect", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> receive(HttpServletRequest request,
                                 @RequestHeader(name = "Stripe-Signature", required = false) String signature) {
        if (!settings.enabled()) {
            throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "stripe_disabled", "Stripe Connect is unavailable.");
        }
        validateSignatureHeader(signature);
        if (!deliveries.tryAcquire()) {
            throw new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "stripe_webhook_busy",
                    "The Connect event could not be processed yet.", Duration.ofSeconds(2));
        }
        try {
            String payload = readPayload(request);
            verify(payload, signature);
            process(payload);
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        } finally {
            deliveries.release();
        }
    }

    private void validateSignatureHeader(String signature) {
        if (signature == null || signature.length() > 1024 || !SIGNATURE_FIELDS.matcher(signature).matches()) {
            throw invalidSignature();
        }
        long now = clock.instant().getEpochSecond();
        long timestamp = 0;
        for (String field : signature.split(",")) {
            if (field.startsWith("t=")) {
                String value = field.substring(2);
                if (timestamp != 0 || !TIMESTAMP.matcher(value).matches() || value.charAt(0) == '0') {
                    throw invalidSignature();
                }
                timestamp = Long.parseLong(value);
            }
        }
        if (timestamp < now - SIGNATURE_TOLERANCE
                || timestamp > now + SIGNATURE_TOLERANCE) {
            throw invalidSignature();
        }
    }

    private static String readPayload(HttpServletRequest request) {
        if (request.getContentLengthLong() > MAX_BODY_BYTES) {
            throw oversizedEvent();
        }
        try {
            byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
            if (body.length > MAX_BODY_BYTES) {
                throw oversizedEvent();
            }
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
        } catch (IOException ex) {
            throw invalidEvent();
        }
    }

    private void verify(String payload, String signature) {
        try {
            Webhook.Signature.verifyHeader(payload, signature, settings.connectWebhookSecret(), SIGNATURE_TOLERANCE, clock);
        } catch (SignatureVerificationException | IllegalArgumentException ex) {
            throw invalidSignature();
        }
    }

    private void process(String body) {
        JsonNode event;
        try {
            event = json.readTree(body);
        } catch (JacksonException ex) {
            throw invalidEvent();
        }
        if (event == null || !event.isObject()) {
            throw invalidEvent();
        }
        String id = event.path("id").asString("");
        JsonNode live = event.path("livemode");
        JsonNode created = event.path("created");
        String type = event.path("type").asString("");
        if (!"event".equals(event.path("object").stringValue()) || !EVENT_ID.matcher(id).matches()
                || !live.isBoolean() || live.booleanValue() || !created.isIntegralNumber()
                || !created.canConvertToLong() || created.longValue() <= 0 || !event.path("type").isString()
                || !event.path("id").isString() || type.isBlank() || type.length() > 64) {
            throw invalidEvent();
        }
        JsonNode data = event.path("data").path("object");
        String account = event.path("account").asString("");
        Boolean matchesAccount = switch (type) {
            case "account.updated" -> "account".equals(data.path("object").stringValue())
                    && account.equals(data.path("id").stringValue());
            case "capability.updated" -> "capability".equals(data.path("object").stringValue())
                    && account.equals(data.path("account").stringValue());
            case "account.application.deauthorized" -> "application".equals(data.path("object").stringValue());
            default -> null;
        };
        if (matchesAccount == null) {
            return;
        }
        JsonNode context = event.path("context");
        if (!matchesAccount || !event.path("account").isString() || !ACCOUNT_ID.matcher(account).matches()
                || account.equals(settings.platformAccountId())
                || (!context.isMissingNode() && !context.isNull() && !account.equals(context.stringValue()))) {
            throw invalidEvent();
        }
        inbox.handle(settings.platformAccountId(), id, type, account);
    }

    private static ApiProblem invalidSignature() {
        return new ApiProblem(HttpStatus.BAD_REQUEST, "stripe_signature_invalid", "The Stripe signature is invalid.");
    }

    private static ApiProblem invalidEvent() {
        return new ApiProblem(HttpStatus.BAD_REQUEST, "stripe_event_invalid", "The Stripe event is invalid.");
    }

    private static ApiProblem oversizedEvent() {
        return new ApiProblem(HttpStatus.CONTENT_TOO_LARGE, "stripe_event_too_large", "The Stripe event exceeds 64 KiB.");
    }
}
