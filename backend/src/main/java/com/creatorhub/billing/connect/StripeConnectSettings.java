package com.creatorhub.billing.connect;

import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("creatorhub.stripe")
public record StripeConnectSettings(
        boolean enabled,
        @DefaultValue("sandbox") String mode,
        String secretKey,
        String connectWebhookSecret,
        String platformAccountId,
        String platformCountry,
        List<String> supportedCountries,
        @DefaultValue("http://127.0.0.1:3000") String frontendUrl,
        String connectReturnUrl,
        String connectRefreshUrl,
        @DefaultValue("15m") Duration freshness,
        @DefaultValue("15s") Duration refreshInterval) {

    static final String RETURN_PATH = "/studio/monetization/return";
    static final String REFRESH_PATH = "/studio/monetization/refresh";
    private static final Set<String> COUNTRIES = Set.copyOf(Arrays.asList(java.util.Locale.getISOCountries()));
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");

    public StripeConnectSettings {
        supportedCountries = supportedCountries == null ? List.of() : List.copyOf(supportedCountries);
    }

    void validate(boolean production) {
        if (!enabled) {
            return;
        }
        if (!"sandbox".equals(mode) || secretKey == null || !secretKey.matches("(sk|rk)_test_[A-Za-z0-9_-]+")) {
            throw new IllegalStateException("Stripe Connect requires an explicit Sandbox API key.");
        }
        if (connectWebhookSecret == null || !connectWebhookSecret.matches("whsec_[A-Za-z0-9_-]+")) {
            throw new IllegalStateException("Stripe Connect requires a signing secret for the Connect event destination.");
        }
        if (!accountId(platformAccountId) || platformCountry == null || !COUNTRIES.contains(platformCountry)
                || !supportedCountries.equals(List.of(platformCountry))) {
            throw new IllegalStateException("Configure the Stripe platform ID and its country as the sole supported country.");
        }
        if (refreshInterval.isNegative() || refreshInterval.isZero()
                || refreshInterval.compareTo(Duration.ofMinutes(5)) > 0
                || freshness.compareTo(refreshInterval) < 0 || freshness.compareTo(Duration.ofHours(1)) > 0) {
            throw new IllegalStateException("Configure bounded Stripe synchronization intervals.");
        }
        URI frontend = uri(frontendUrl);
        if (frontend.getHost() == null || frontend.getUserInfo() != null || frontend.getRawQuery() != null
                || frontend.getRawFragment() != null || !frontend.getRawPath().isEmpty()
                || !("https".equals(frontend.getScheme()) || !production && "http".equals(frontend.getScheme())
                        && LOOPBACK.contains(frontend.getHost()))) {
            throw new IllegalStateException("Configure a trusted HTTPS Stripe callback origin or a development loopback origin.");
        }
        returnUrl();
        refreshUrl();
    }

    String returnUrl() {
        return callback(connectReturnUrl, RETURN_PATH);
    }

    String refreshUrl() {
        return callback(connectRefreshUrl, REFRESH_PATH);
    }

    private String callback(String configured, String path) {
        URI expected = uri(frontendUrl + path);
        if (configured != null && !configured.isBlank() && !expected.equals(uri(configured))) {
            throw new IllegalStateException("Stripe callbacks must use the exact CreatorHub Studio routes and trusted origin.");
        }
        return expected.toASCIIString();
    }

    private static URI uri(String value) {
        try {
            return URI.create(value);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("Configure valid Stripe callback URLs.");
        }
    }

    static boolean accountId(String value) {
        return value != null && value.length() <= 64 && value.matches("acct_[A-Za-z0-9]+");
    }

    @Override
    public String toString() {
        return "StripeConnectSettings[enabled=" + enabled + "]";
    }
}
