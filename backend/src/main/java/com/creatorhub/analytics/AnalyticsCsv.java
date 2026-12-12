package com.creatorhub.analytics;

import java.nio.charset.StandardCharsets;

import static com.creatorhub.analytics.AnalyticsModels.Availability.UNAVAILABLE;
import static com.creatorhub.analytics.AnalyticsModels.Overview;

final class AnalyticsCsv {
    private AnalyticsCsv() { }

    enum Report {
        REVENUE, TIERS, CONTENT;

        static Report parse(String value) {
            return switch (value) {
                case "revenue" -> REVENUE;
                case "tiers" -> TIERS;
                case "content" -> CONTENT;
                default -> throw AnalyticsRange.invalid("Choose a revenue, tiers or content export.");
            };
        }
    }

    static byte[] export(Report type, Overview overview) {
        var csv = new StringBuilder();
        switch (type) {
            case REVENUE -> revenue(csv, overview);
            case TIERS -> tiers(csv, overview);
            case CONTENT -> content(csv, overview);
        }
        return csv.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void revenue(StringBuilder csv, Overview overview) {
        row(csv, "bucket_date", "timezone", "currency", "gross_minor", "payments", "first_paid_members", "history_status");
        boolean available = overview.financialHistoryStatus() != UNAVAILABLE;
        for (var revenue : overview.revenue()) {
            for (var point : revenue.series()) {
                row(csv, point.date(), overview.range().timezone(), revenue.currency(), available ? point.grossMinor() : null,
                        available ? point.payments() : null, available ? point.newPaidMembers() : null, overview.financialHistoryStatus());
            }
        }
    }

    private static void tiers(StringBuilder csv, Overview overview) {
        row(csv, "tier", "status", "currency", "gross_minor", "payments", "active", "monthly", "yearly", "mrr_minor", "tiers_truncated");
        boolean available = overview.financialHistoryStatus() != UNAVAILABLE;
        for (var tier : overview.tiers()) {
            if (tier.revenue().isEmpty()) {
                row(csv, tier.name(), tier.status(), null, null, null, tier.activeMembers(), tier.monthlyMembers(),
                        tier.yearlyMembers(), null, overview.tiersTruncated());
            }
            for (var revenue : tier.revenue()) {
                row(csv, tier.name(), tier.status(), revenue.currency(), available ? revenue.grossMinor() : null,
                        available ? revenue.payments() : null, tier.activeMembers(), tier.monthlyMembers(), tier.yearlyMembers(),
                        revenue.mrrMinor(), overview.tiersTruncated());
            }
        }
    }

    private static void content(StringBuilder csv, Overview overview) {
        row(csv, "post", "status", "likes_in_period", "undated_surviving_likes", "root_comments_in_period", "replies_in_period");
        for (var post : overview.content().topPosts()) {
            row(csv, post.title(), post.status(), post.likes(), post.undatedLikes(), post.comments(), post.replies());
        }
    }

    private static void row(StringBuilder csv, Object... fields) {
        for (int index = 0; index < fields.length; index++) {
            if (index > 0) csv.append(',');
            if (fields[index] != null) csv.append(cell(fields[index].toString()));
        }
        csv.append("\r\n");
    }

    static String cell(String value) {
        // Check the first non-space character as some spreadsheet readers trim before interpreting a formula.
        int leading = 0;
        while (leading < value.length()) {
            char character = value.charAt(leading);
            if (!Character.isWhitespace(character) && !Character.isSpaceChar(character) && character != '\ufeff') break;
            leading++;
        }
        boolean formula = leading < value.length() && "=+-@".indexOf(value.charAt(leading)) >= 0;
        boolean control = !value.isEmpty() && "\t\r\n".indexOf(value.charAt(0)) >= 0;
        return "\"" + (formula || control ? "'" : "") + value.replace("\"", "\"\"") + "\"";
    }
}
