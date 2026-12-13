package com.creatorhub.analytics;

import com.creatorhub.billing.connect.StripeConnectSettings;
import com.creatorhub.billing.entitlement.PaidMembershipEntitlements;
import com.creatorhub.billing.entitlement.PaidMembershipEntitlements.CreatorCoverage;
import com.creatorhub.creator.CreatorProfileAccess;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;

import static com.creatorhub.analytics.AnalyticsFinance.CollectionTotal;
import static com.creatorhub.analytics.AnalyticsModels.*;

@Service
class CreatorAnalytics {
    private static final BigInteger TWELVE = BigInteger.valueOf(12);
    private final CreatorProfileAccess access;
    private final AnalyticsFinance finance;
    private final AnalyticsAudience audience;
    private final PaidMembershipEntitlements entitlements;
    private final StripeConnectSettings identity;
    private final Clock clock;
    private final int maximumDays;

    CreatorAnalytics(CreatorProfileAccess access, AnalyticsFinance finance, AnalyticsAudience audience,
                     PaidMembershipEntitlements entitlements, StripeConnectSettings identity, Clock clock,
                     @Value("${creatorhub.analytics.max-custom-days:366}") int maximumDays) {
        if (maximumDays < 90 || maximumDays > 366) throw new IllegalArgumentException("Analytics range limit must be 90–366 days.");
        this.access = access;
        this.finance = finance;
        this.audience = audience;
        this.entitlements = entitlements;
        this.identity = identity;
        this.clock = clock;
        this.maximumDays = maximumDays;
    }

    @PreAuthorize("hasRole('CREATOR')")
    @Transactional(isolation = Isolation.REPEATABLE_READ, readOnly = true)
    public Overview overview(Jwt jwt, Integer days, String start, String end, String timezone, String selectedCurrency) {
        UUID creator = access.owner(jwt);
        Instant at = clock.instant();
        Period range = AnalyticsRange.normalize(at, days, start, end, timezone, maximumDays);
        String selection = AnalyticsRange.currency(selectedCurrency);
        String platform = identity.platformAccountId();
        boolean historyAvailable = "sandbox".equals(identity.mode()) && platform != null && !platform.isBlank();
        String scope = historyAvailable ? platform : "";

        var catalog = audience.catalogCurrency(creator);
        var currencies = new TreeSet<>(catalog);
        var coverage = entitlements.creatorCoverage(creator, at);
        coverage.forEach(row -> currencies.add(row.currency()));
        var collectionSnapshot = finance.collections(creator, scope, range, at);
        var collections = collectionSnapshot.totals();
        collections.forEach(row -> currencies.add(row.currency()));
        var observations = finance.observations(creator, scope, range, at, entitlements.freshnessCutoff(at));
        Availability historyStatus = !historyAvailable ? Availability.UNAVAILABLE
                : collectionSnapshot.incomplete() ? Availability.PARTIAL : Availability.CURRENT;
        Availability snapshotStatus = !entitlements.currentCoverageAvailable() ? Availability.UNAVAILABLE
                : observations.stale() ? Availability.PARTIAL : Availability.CURRENT;

        Cohort cohort = cohort(coverage);
        List<String> displayedCurrencies = selection == null ? List.copyOf(currencies) : List.of(selection);
        var currencyTotals = new HashMap<String, CollectionTotal>();
        var trends = new HashMap<String, Map<Integer, CollectionTotal>>();
        var tierTotals = new HashMap<UUID, Map<String, CollectionTotal>>();
        for (var row : collections) {
            if (row.bucket() != null) trends.computeIfAbsent(row.currency(), ignored -> new HashMap<>()).put(row.bucket(), row);
            else if (row.tierId() != null) tierTotals.computeIfAbsent(row.tierId(), ignored -> new HashMap<>()).put(row.currency(), row);
            else currencyTotals.put(row.currency(), row);
        }
        long newMembers = currencyTotals.values().stream().mapToLong(CollectionTotal::newPaidMembers).sum();
        var members = new Members(cohort.active(), cohort.monthly(), cohort.yearly(), cohort.scheduled(),
                observations.expiredAccess(), observations.paymentProblems(), newMembers, observations.endedMemberships(),
                snapshotStatus, null, observations.oldestLifecycleObservationAt());

        var revenue = displayedCurrencies.stream().map(currency -> revenue(currency, range, currencyTotals.get(currency),
                trends.getOrDefault(currency, Map.of()), cohort(coverage.stream().filter(row -> row.currency().equals(currency)).toList()),
                snapshotStatus)).toList();
        var catalogTiers = audience.tiers(creator);
        var tiers = catalogTiers.stream().limit(AnalyticsAudience.TIER_LIMIT).map(tier -> {
            var tierCoverage = coverage.stream().filter(row -> row.tierId().equals(tier.id())).toList();
            var tierCollected = tierTotals.getOrDefault(tier.id(), Map.of());
            var tierCohort = cohort(tierCoverage);
            var tierRevenue = displayedCurrencies.stream().filter(currency -> catalog.contains(currency)
                            || tierCollected.containsKey(currency) || tierCoverage.stream().anyMatch(row -> row.currency().equals(currency)))
                    .map(currency -> {
                        CollectionTotal collected = tierCollected.get(currency);
                        var recurring = cohort(tierCoverage.stream().filter(row -> row.currency().equals(currency)).toList());
                        return new TierRevenue(currency, gross(collected), count(collected),
                                snapshotStatus == Availability.CURRENT ? rounded(recurring.annual(), TWELVE) : null);
                    }).toList();
            return new Tier(tier.id(), tier.name(), tier.status(), tierCohort.active(), tierCohort.monthly(), tierCohort.yearly(), tierRevenue);
        }).toList();

        return new Overview(at, range, List.copyOf(currencies), historyStatus, revenue, members,
                audience.audience(creator, range, at, cohort.active(), cohort.paidFollowers()), tiers,
                catalogTiers.size() > AnalyticsAudience.TIER_LIMIT,
                audience.content(creator, range, at), finance.activity(creator, scope, range, at));
    }

    private static Revenue revenue(String currency, Period range, CollectionTotal total,
                                   Map<Integer, CollectionTotal> trend, Cohort cohort, Availability snapshotStatus) {
        int buckets = Math.toIntExact(ChronoUnit.DAYS.between(range.startDate(), range.endDate()) / range.bucketDays()) + 1;
        var series = new ArrayList<RevenuePoint>(buckets);
        for (int bucket = 0; bucket < buckets; bucket++) {
            var row = trend.get(bucket);
            series.add(new RevenuePoint(range.startDate().plusDays((long) bucket * range.bucketDays()), gross(row), count(row),
                    row == null ? 0 : row.newPaidMembers()));
        }
        BigInteger fees = total == null ? BigInteger.ZERO : total.fees();
        boolean current = snapshotStatus == Availability.CURRENT;
        return new Revenue(currency, gross(total), fees == null ? null : fees.toString(), fees == null ? null
                : (total == null ? BigInteger.ZERO : total.gross().subtract(fees)).toString(), count(total),
                total == null ? 0 : total.renewals(), List.copyOf(series), new Recurring(cohort.active(),
                current ? rounded(cohort.annual(), TWELVE) : null, current ? cohort.annual().toString() : null,
                current && cohort.active() > 0 ? rounded(cohort.annual(), TWELVE.multiply(BigInteger.valueOf(cohort.active()))) : null));
    }

    private static String gross(CollectionTotal row) { return row == null ? "0" : row.gross().toString(); }

    private static long count(CollectionTotal row) { return row == null ? 0 : row.payments(); }

    static String rounded(BigInteger numerator, BigInteger denominator) {
        return new BigDecimal(numerator).divide(new BigDecimal(denominator), 0, RoundingMode.HALF_UP).toPlainString();
    }

    private static Cohort cohort(List<CreatorCoverage> rows) {
        long active = 0, monthly = 0, yearly = 0, scheduled = 0, overlap = 0;
        BigInteger annual = BigInteger.ZERO;
        for (var row : rows) {
            active += row.active();
            monthly += row.monthly();
            yearly += row.yearly();
            scheduled += row.scheduledCancellations();
            overlap += row.paidFollowers();
            annual = annual.add(row.annualMinor());
        }
        return new Cohort(active, monthly, yearly, scheduled, overlap, annual);
    }

    private record Cohort(long active, long monthly, long yearly, long scheduled, long paidFollowers, BigInteger annual) { }
}
