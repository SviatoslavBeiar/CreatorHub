package com.creatorhub.notification;

import com.creatorhub.shared.exception.ApiProblem;
import com.creatorhub.shared.outbox.DomainOutbox.Kind;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

final class NotificationModels {
    private NotificationModels() {}

    enum Category { COMMUNITY, CONTENT, MEMBERSHIP, BILLING, ACCOUNT }
    enum Channel { IN_APP, EMAIL }

    record Preference(@NotNull Kind kind, @NotNull Channel channel, @NotNull Boolean enabled) {}
    record PreferencePatch(@NotEmpty @Size(max = 50) List<@NotNull @Valid Preference> preferences) {}
    record Item(UUID id, Kind kind, Category category, String message, String targetPath, Instant createdAt, Instant readAt) {}
    record Page(List<Item> items, int page, int size, long total) {}
    record Unread(long count) {}
    record Event(UUID id, String type, int version, UUID resource, UUID actor, UUID related, UUID recipient,
                 Instant occurredAt, UUID cursor) {
        Kind kind() { return Kind.valueOf(type); }
    }
    record Entry(UUID id, Event event, Instant createdAt, Instant readAt) {}
    record Claim(UUID id, UUID lease, int attempts) {}
    record Delivery(UUID recipient, Event event) {}
    record Candidate(UUID recipient, boolean follower) {}

    static Category category(Kind kind) {
        return switch (kind) {
            case FOLLOW_CREATED, COMMENT_CREATED, COMMENT_REPLY_CREATED, POST_LIKED, COMMENT_LIKED -> Category.COMMUNITY;
            case POST_PUBLISHED, PLATFORM_CONTENT_HIDDEN, PLATFORM_CONTENT_RESTORED -> Category.CONTENT;
            case MEMBERSHIP_STARTED, MEMBERSHIP_RENEWED, MEMBERSHIP_CANCELLATION_SCHEDULED, MEMBERSHIP_RESUMED, MEMBERSHIP_ENDED -> Category.MEMBERSHIP;
            case PAYMENT_SUCCEEDED, PAYMENT_FAILED, PAYMENT_RECOVERED -> Category.BILLING;
            case CONNECT_ACCOUNT_READY, CONNECT_ACCOUNT_RESTRICTED, ACCOUNT_RESTRICTED, ACCOUNT_RESTORED,
                 REPORT_RESOLVED, REPORT_DISMISSED -> Category.ACCOUNT;
        };
    }

    static boolean supportsEmail(Kind kind) {
        return switch (kind) {
            case PAYMENT_SUCCEEDED, MEMBERSHIP_RENEWED, PAYMENT_FAILED, PAYMENT_RECOVERED, MEMBERSHIP_CANCELLATION_SCHEDULED -> true;
            default -> false;
        };
    }

    static String message(Kind kind) {
        return switch (kind) {
            case FOLLOW_CREATED -> "Someone followed your creator page.";
            case COMMENT_CREATED -> "Someone commented on your post.";
            case COMMENT_REPLY_CREATED -> "Someone replied to your comment.";
            case POST_LIKED -> "Someone liked your post.";
            case COMMENT_LIKED -> "Someone liked your comment.";
            case POST_PUBLISHED -> "A creator you follow or support published a post.";
            case MEMBERSHIP_STARTED -> "You have a new paid member.";
            case MEMBERSHIP_RENEWED -> "Your membership renewed successfully.";
            case MEMBERSHIP_CANCELLATION_SCHEDULED -> "Your membership cancellation is scheduled.";
            case MEMBERSHIP_RESUMED -> "Your membership will continue renewing.";
            case MEMBERSHIP_ENDED -> "Your membership ended.";
            case PAYMENT_SUCCEEDED -> "Your membership payment was confirmed.";
            case PAYMENT_FAILED -> "Your membership payment failed. Review your payment method.";
            case PAYMENT_RECOVERED -> "Your membership payment was recovered.";
            case CONNECT_ACCOUNT_READY -> "Your creator payment account is ready.";
            case CONNECT_ACCOUNT_RESTRICTED -> "Your creator payment account needs attention.";
            case ACCOUNT_RESTRICTED -> "Your account was restricted.";
            case ACCOUNT_RESTORED -> "Your account access was restored.";
            case REPORT_RESOLVED -> "Staff finished reviewing your report.";
            case REPORT_DISMISSED -> "Staff closed your report without taking action.";
            case PLATFORM_CONTENT_HIDDEN -> "Staff restricted the visibility of one of your resources.";
            case PLATFORM_CONTENT_RESTORED -> "Staff removed a platform visibility restriction from one of your resources.";
        };
    }

    static String fixedTarget(Kind kind) {
        return switch (kind) {
            case PAYMENT_SUCCEEDED, PAYMENT_RECOVERED -> "/settings/payments";
            case PAYMENT_FAILED -> "/settings/memberships";
            case MEMBERSHIP_RENEWED, MEMBERSHIP_CANCELLATION_SCHEDULED, MEMBERSHIP_RESUMED, MEMBERSHIP_ENDED -> "/settings/memberships";
            case CONNECT_ACCOUNT_READY, CONNECT_ACCOUNT_RESTRICTED, MEMBERSHIP_STARTED -> "/studio/monetization";
            case ACCOUNT_RESTRICTED, ACCOUNT_RESTORED -> "/settings/account";
            case REPORT_RESOLVED, REPORT_DISMISSED -> "/reports";
            default -> null;
        };
    }

    static ApiProblem invalid(String message) {
        return new ApiProblem(HttpStatus.BAD_REQUEST, "validation_failed", message);
    }

    static ApiProblem missing() {
        return new ApiProblem(HttpStatus.NOT_FOUND, "notification_not_found", "This notification is unavailable.");
    }
}
