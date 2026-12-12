package com.creatorhub.analytics;

import com.creatorhub.shared.exception.ApiProblem;
import org.springframework.http.HttpStatus;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Set;

import static com.creatorhub.analytics.AnalyticsModels.Period;

final class AnalyticsRange {
    private static final Set<String> ZONES = ZoneId.getAvailableZoneIds();
    private static final Set<String> CURRENCIES = Set.of("PLN", "USD", "EUR", "GBP");

    private AnalyticsRange() { }

    static Period normalize(Instant now, Integer days, String start, String end, String timezone, int maxDays) {
        String zoneName = timezone == null ? "UTC" : timezone;
        if (!ZONES.contains(zoneName)) throw invalid("Select an IANA reporting timezone.");
        ZoneId zone = ZoneId.of(zoneName);
        LocalDate today = LocalDate.ofInstant(now, zone);
        LocalDate first;
        LocalDate last;
        if (start != null || end != null) {
            if (days != null || start == null || end == null) {
                throw invalid("Choose a preset or provide both custom dates.");
            }
            first = date(start);
            last = date(end);
        } else {
            int preset = days == null ? 30 : days;
            if (preset != 7 && preset != 30 && preset != 90) throw invalid("Choose a 7, 30 or 90 day preset.");
            first = today.minusDays(preset - 1L);
            last = today;
        }
        long length = ChronoUnit.DAYS.between(first, last) + 1;
        if (length < 1 || length > maxDays || last.isAfter(today)) {
            throw invalid("Use a nonfuture reporting range from 1 through " + maxDays + " days.");
        }
        // Build boundaries as calendar days in the reporting zone; 23- and 25-hour days are intentional.
        return new Period(first.atStartOfDay(zone).toInstant(), last.plusDays(1).atStartOfDay(zone).toInstant(),
                first, last, zoneName, length <= 31 ? 1 : length <= 120 ? 7 : 30);
    }

    static String currency(String currency) {
        if (currency != null && !CURRENCIES.contains(currency)) throw invalid("Select a supported reporting currency.");
        return currency;
    }

    static ApiProblem invalid(String message) {
        return new ApiProblem(HttpStatus.BAD_REQUEST, "analytics_invalid_report", message);
    }

    private static LocalDate date(String input) {
        if (!input.matches("\\d{4}-\\d{2}-\\d{2}")) throw invalid("Use dates in YYYY-MM-DD format.");
        try {
            LocalDate date = LocalDate.parse(input);
            if (date.getYear() < 1) throw invalid("Use a date from year 0001 onwards.");
            return date;
        } catch (DateTimeException exception) {
            throw invalid("Use a valid calendar date.");
        }
    }
}
