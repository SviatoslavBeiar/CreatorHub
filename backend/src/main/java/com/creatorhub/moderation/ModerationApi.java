package com.creatorhub.moderation;

import com.creatorhub.admin.AdminApi.Page;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class ModerationApi {
    private ModerationApi() {}

    public enum TargetType { USER, CREATOR, POST, COMMENT }

    public enum Category { SPAM, HARASSMENT, INAPPROPRIATE_CONTENT, FRAUD, IMPERSONATION, COPYRIGHT, OTHER }

    public enum CaseStatus { OPEN, IN_REVIEW, RESOLVED, DISMISSED }

    public enum Resolution { NO_ACTION, REVIEW_COMPLETED }

    public enum Effect { NONE, HIDE }

    public enum ActionKind { ASSIGNED, REVIEWED, RESOLVED, DISMISSED, HIDDEN, RESTORED }

    public enum StaffAction { ASSIGN, RESOLVE, DISMISS, HIDE, RESTORE }

    public record SubmitReport(@NotNull TargetType targetType, UUID targetId,
                               @Pattern(regexp = "[A-Za-z0-9_]{3,32}") String targetUsername,
                               @NotNull Category category, @Size(max = 1000) String explanation) {
        public SubmitReport {
            if (explanation != null) {
                explanation = explanation.replace("\r\n", "\n").strip();
                if (explanation.isEmpty()) explanation = null;
            }
        }
    }

    public record ReportReceipt(UUID id, TargetType targetType, Instant submittedAt, CaseStatus status,
                                Resolution resolution) {}

    public record CaseSummary(UUID id, TargetType targetType, UUID targetId, UUID ownerId, UUID assigneeId,
                              CaseStatus status, Instant createdAt, Instant resolvedAt, long reportCount,
                              boolean platformRestricted) {}

    public record CaseReport(UUID id, UUID reporterId, Category category, String explanation, Instant submittedAt) {}

    public record CaseAction(ActionKind kind, UUID actorId, String reason, Instant createdAt,
                             UUID previousAssigneeId, UUID assigneeId) {}

    public record CaseDetail(CaseSummary summary, String resolutionReason, Page<CaseReport> reports,
                             List<CaseAction> actions, boolean actionsTruncated, List<StaffAction> allowedActions) {
        public CaseDetail {
            actions = List.copyOf(actions);
            allowedActions = List.copyOf(allowedActions);
        }
    }

    public record Assignment(UUID assigneeId) {}

    public record Decision(@NotBlank @Size(min = 10, max = 500) String reason, Effect action) {
        public Decision {
            reason = reason == null ? null : reason.strip();
            action = action == null ? Effect.NONE : action;
        }
    }

    public record Reason(@NotBlank @Size(min = 10, max = 500) String reason) {
        public Reason { reason = reason == null ? null : reason.strip(); }
    }
}
