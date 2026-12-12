package com.creatorhub.analytics;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

final class AnalyticsModels {
    private AnalyticsModels() { }

    enum Availability { CURRENT, PARTIAL, UNAVAILABLE }

    record Period(Instant start, Instant endExclusive, LocalDate startDate, LocalDate endDate,
                  String timezone, int bucketDays) { }

    record Overview(Instant generatedAt, Period range, List<String> currencies, Availability financialHistoryStatus,
                    List<Revenue> revenue, Members members, Audience audience, List<Tier> tiers, boolean tiersTruncated,
                    Content content, List<Activity> activity) { }

    record Revenue(String currency, String grossMinor, String platformFeesMinor, String afterPlatformFeesMinor,
                   long payments, long renewals, List<RevenuePoint> series, Recurring recurring) { }

    record RevenuePoint(LocalDate date, String grossMinor, long payments, long newPaidMembers) { }

    record Recurring(long activeMembers, String mrrMinor, String arrMinor, String arpuMinor) { }

    record Members(long active, long monthly, long yearly, long scheduledCancellations, long expiredAccess,
                   long paymentProblems, long newPaidMembers, long endedMemberships, Availability snapshotStatus,
                   String churnPercent, Instant oldestLifecycleObservationAt) { }

    record Audience(long followers, long newSurvivingFollows, long paidFollowers, long uniqueCurrentAudience) { }

    record Tier(UUID id, String name, String status, long activeMembers, long monthlyMembers, long yearlyMembers,
                List<TierRevenue> revenue) { }

    record TierRevenue(String currency, String grossMinor, long payments, String mrrMinor) { }

    record Content(long publishedPosts, long draftPosts, long likes, long undatedLikes, long comments, long replies,
                   List<TopPost> topPosts) { }

    record TopPost(UUID id, String title, String status, long likes, long undatedLikes, long comments, long replies) { }

    record Activity(String kind, Instant occurredAt, String label) { }
}
