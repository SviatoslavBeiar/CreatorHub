package com.creatorhub.analytics;

import com.creatorhub.shared.exception.ApiProblem;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AnalyticsContractsTest {
    private static final Instant CLOCK = Instant.parse("2026-12-01T10:00:00Z");

    @Test
    void dateBoundariesRespectDaylightSavingAndLeapDays() {
        var shortDay = AnalyticsRange.normalize(CLOCK, null, "2026-03-29", "2026-03-29", "Europe/Warsaw", 366);
        assertThat(shortDay.start()).isEqualTo("2026-03-28T23:00:00Z");
        assertThat(Duration.between(shortDay.start(), shortDay.endExclusive())).isEqualTo(Duration.ofHours(23));
        var longDay = AnalyticsRange.normalize(CLOCK, null, "2026-10-25", "2026-10-25", "Europe/Warsaw", 366);
        assertThat(Duration.between(longDay.start(), longDay.endExclusive())).isEqualTo(Duration.ofHours(25));
        var leap = AnalyticsRange.normalize(CLOCK, null, "2024-02-29", "2024-02-29", null, 366);
        assertThat(leap.endExclusive()).isEqualTo("2024-03-01T00:00:00Z");
        assertThat(AnalyticsRange.normalize(CLOCK, 90, null, null, null, 366).bucketDays()).isEqualTo(7);
        assertThat(AnalyticsRange.normalize(CLOCK, null, null, null, null, 366).endDate()).isEqualTo(LocalDate.parse("2026-12-01"));
    }

    @Test
    void invalidAndFutureRangesFailClosed() {
        assertThatThrownBy(() -> AnalyticsRange.normalize(CLOCK, null, "2024-03-01", "2026-11-30", "UTC", 366))
                .isInstanceOf(ApiProblem.class);
        assertThatThrownBy(() -> AnalyticsRange.normalize(CLOCK, null, "2026-12-01", "2026-12-02", "UTC", 366))
                .isInstanceOf(ApiProblem.class);
        assertThatThrownBy(() -> AnalyticsRange.normalize(CLOCK, 7, "2026-12-01", "2026-12-01", "UTC", 366))
                .isInstanceOf(ApiProblem.class);
        assertThatThrownBy(() -> AnalyticsRange.currency("USD,PLN")).isInstanceOf(ApiProblem.class);
    }

    @Test
    void recurringArithmeticRoundsAtPresentationAndCsvQuotesFormulaLikeLabels() {
        BigInteger annual = BigInteger.valueOf(2_000).multiply(BigInteger.valueOf(12)).add(BigInteger.valueOf(20_000));
        assertThat(CreatorAnalytics.rounded(annual, BigInteger.valueOf(12))).isEqualTo("3667");
        assertThat(annual.toString()).isEqualTo("44000");
        assertThat(CreatorAnalytics.rounded(annual, BigInteger.valueOf(24))).isEqualTo("1833");
        assertThat(AnalyticsCsv.cell("\t=HYPERLINK(\"test\")")).isEqualTo("\"'\t=HYPERLINK(\"\"test\"\")\"");
        assertThat(AnalyticsCsv.cell("one, two")).isEqualTo("\"one, two\"");
    }
}
