package com.creatorhub.auth.security;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.core.io.Resource;

@ConfigurationProperties("creatorhub.auth")
public record AuthSettings(
        @DefaultValue("15m") Duration accessTtl,
        @DefaultValue("30d") Duration refreshTtl,
        @DefaultValue("24h") Duration verificationTtl,
        @DefaultValue("30m") Duration resetTtl,
        @DefaultValue("3s") Duration replayGrace,
        @DefaultValue("true") boolean secureCookies,
        @DefaultValue("http://127.0.0.1:3000") URI frontendUrl,
        @DefaultValue("accounts@creatorhub.test") String mailFrom,
        @DefaultValue("urn:creatorhub") String issuer,
        @DefaultValue("creatorhub-api") String audience,
        Resource privateKey,
        Resource publicKey,
        @DefaultValue("19456") int argonMemoryKib,
        @DefaultValue("2") int argonIterations) {

    public AuthSettings {
        Objects.requireNonNull(frontendUrl, "A frontend origin is required.");
        if (frontendUrl.getHost() == null || frontendUrl.getRawUserInfo() != null || frontendUrl.getRawQuery() != null
                || frontendUrl.getRawFragment() != null || !frontendUrl.getPath().isEmpty()
                || !java.util.Set.of("http", "https").contains(frontendUrl.getScheme())) {
            throw new IllegalArgumentException("Configure an HTTP or HTTPS frontend origin without a trailing slash.");
        }
        if (java.util.List.of(accessTtl, refreshTtl, verificationTtl, resetTtl, replayGrace)
                .stream().anyMatch(duration -> duration.isNegative() || duration.isZero())
                || accessTtl.compareTo(Duration.ofSeconds(1)) < 0
                || replayGrace.compareTo(Duration.ofSeconds(10)) > 0) {
            throw new IllegalArgumentException("Invalid authentication lifetime configuration.");
        }
        if (argonMemoryKib < 19456 || argonIterations < 2) {
            throw new IllegalArgumentException("Argon2 settings are below the application minimum.");
        }
    }
}
