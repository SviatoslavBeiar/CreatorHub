package com.creatorhub.billing.checkout;

import com.creatorhub.billing.connect.StripeConnectSettings;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("creatorhub.stripe.checkout")
public record StripeCheckoutSettings(boolean enabled, String platformWebhookSecret,
        @DefaultValue("10") BigDecimal platformFeePercent, @DefaultValue("60m") Duration sessionTtl,
        String successUrl, String cancelUrl) {

    public static boolean supports(String currency, long amountMinor) {
        if (amountMinor > 99_999_999) return false;
        return ("PLN".equals(currency) && amountMinor >= 200)
                || ("USD".equals(currency) && amountMinor >= 100);
    }

    void validate(StripeConnectSettings connect) {
        if (!enabled) return;
        if (!connect.enabled() || !"sandbox".equals(connect.mode()) || !"PL".equals(connect.platformCountry())
                || connect.secretKey() == null || !connect.secretKey().matches("(sk|rk)_test_[A-Za-z0-9_-]+")) {
            throw new IllegalStateException("Checkout requires the verified Poland Stripe Sandbox configuration.");
        }
        if (platformWebhookSecret == null || !platformWebhookSecret.matches("whsec_[A-Za-z0-9_-]+")) {
            throw new IllegalStateException("Configure the Stripe platform webhook signing secret for Checkout.");
        }
        if (platformFeePercent.signum() < 0 || platformFeePercent.compareTo(new BigDecimal("100")) > 0
                || platformFeePercent.stripTrailingZeros().scale() > 2) {
            throw new IllegalStateException("Configure a Stripe application fee between 0 and 100 with at most two decimal places.");
        }
        if (sessionTtl.compareTo(Duration.ofMinutes(31)) < 0 || sessionTtl.compareTo(Duration.ofHours(24)) > 0
                || sessionTtl.getNano() != 0) {
            throw new IllegalStateException("Configure an integral Checkout lifetime from 31 minutes through 24 hours.");
        }
        successBase(connect);
        cancelBase(connect);
    }

    String successBase(StripeConnectSettings connect) {
        return callback(connect, successUrl, "/checkout/success");
    }

    String cancelBase(StripeConnectSettings connect) {
        return callback(connect, cancelUrl, "/checkout/cancel");
    }

    private static String callback(StripeConnectSettings connect, String value, String path) {
        URI expected = URI.create(connect.frontendUrl() + path);
        try {
            if (value == null || value.isBlank() || expected.equals(URI.create(value))) return expected.toASCIIString();
        } catch (IllegalArgumentException ignored) {
            // Return a configuration error without exposing the supplied value.
        }
        throw new IllegalStateException("Checkout callbacks must match the configured frontend origin and checkout paths.");
    }

    @Override public String toString() { return "StripeCheckoutSettings[enabled=" + enabled + "]"; }
}
