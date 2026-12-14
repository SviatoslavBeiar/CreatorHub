package com.creatorhub.admin;

import java.math.BigInteger;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import com.creatorhub.admin.AdminApi.Availability;
import com.creatorhub.admin.AdminApi.FinancialCurrency;
import com.creatorhub.admin.AdminApi.FinancialOverview;
import com.creatorhub.analytics.PlatformCollections;
import com.creatorhub.billing.entitlement.PaidMembershipEntitlements;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class AdminFinancialReports {
    private static final LocalDate EARLIEST = LocalDate.of(1, 1, 1);
    private static final int MAX_DAYS = 366;
    private final Clock clock;
    private final PlatformCollections collections;
    private final PaidMembershipEntitlements entitlements;

    AdminFinancialReports(Clock clock, PlatformCollections collections, PaidMembershipEntitlements entitlements) {
        this.clock = clock;
        this.collections = collections;
        this.entitlements = entitlements;
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public FinancialOverview overview(LocalDate from, LocalDate to) {
        var now = clock.instant();
        LocalDate today = now.atOffset(ZoneOffset.UTC).toLocalDate();
        if (from == null && to == null) {
            from = today.minusDays(29);
            to = today;
        }
        if (from == null || to == null || from.isBefore(EARLIEST) || from.isAfter(to)
                || to.isAfter(today) || ChronoUnit.DAYS.between(from, to) >= MAX_DAYS) {
            throw AdminProblems.invalid("invalid_date_range", "Provide both UTC dates within an inclusive range of up to 366 days.");
        }
        var history = collections.read(from.atStartOfDay().toInstant(ZoneOffset.UTC),
                to.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC), now);
        var membership = entitlements.platformCoverage(now);
        Map<String, PlatformCollections.Currency> payments = new TreeMap<>();
        history.currencies().forEach(currency -> payments.put(currency.currency(), currency));
        var currencies = new TreeSet<>(payments.keySet());
        membership.ifPresent(totals -> currencies.addAll(totals.keySet()));
        boolean historyAvailable = history.availability() != PlatformCollections.Availability.UNAVAILABLE;
        var totals = currencies.stream().map(currency -> currency(currency, historyAvailable, payments.get(currency),
                membership.map(members -> members.getOrDefault(currency, 0L)).orElse(null))).toList();
        return new FinancialOverview(from, to, Availability.valueOf(history.availability().name()),
                membership.isPresent() ? Availability.CURRENT : Availability.UNAVAILABLE, totals);
    }

    private static FinancialCurrency currency(String code, boolean historyAvailable, PlatformCollections.Currency collected,
                                              Long members) {
        if (!historyAvailable) return new FinancialCurrency(code, null, null, null, null, members);
        if (collected == null) return new FinancialCurrency(code, "0", "0", "0", 0L, members);
        BigInteger fees = collected.fees();
        return new FinancialCurrency(code, collected.gross().toString(), fees == null ? null : fees.toString(),
                fees == null ? null : collected.gross().subtract(fees).toString(), collected.payments(), members);
    }
}
