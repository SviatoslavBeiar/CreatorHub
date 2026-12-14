package com.creatorhub.analytics;

import java.math.BigInteger;
import java.time.Instant;
import java.util.List;

import com.creatorhub.billing.connect.StripeConnectSettings;
import org.springframework.stereotype.Service;

/** Provides aggregate, read-only ordinary payment evidence to the administration module. */
@Service
public class PlatformCollections {
    private final AnalyticsFinance finance;
    private final StripeConnectSettings identity;

    PlatformCollections(AnalyticsFinance finance, StripeConnectSettings identity) {
        this.finance = finance;
        this.identity = identity;
    }

    public Report read(Instant from, Instant to, Instant at) {
        String platform = identity.platformAccountId();
        if (!"sandbox".equals(identity.mode()) || platform == null || platform.isBlank()) {
            return new Report(Availability.UNAVAILABLE, List.of());
        }
        return finance.platformCollections(platform, from, to, at);
    }

    public enum Availability { CURRENT, PARTIAL, UNAVAILABLE }

    public record Currency(String currency, BigInteger gross, BigInteger fees, long payments) {}

    public record Report(Availability availability, List<Currency> currencies) {
        public Report { currencies = List.copyOf(currencies); }
    }
}
