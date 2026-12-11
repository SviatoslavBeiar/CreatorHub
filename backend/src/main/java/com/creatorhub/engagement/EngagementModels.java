package com.creatorhub.engagement;

import com.creatorhub.post.PostEngagementAccess;
import com.creatorhub.shared.exception.ApiProblem;
import org.springframework.http.HttpStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

final class EngagementModels {
    private EngagementModels() {}

    enum Visibility { VISIBLE, HIDDEN, DELETED }

    enum Sort {
        NEWEST("c.created_at desc, c.id desc"),
        OLDEST("c.created_at asc, c.id asc"),
        MOST_LIKED("like_count desc, c.created_at desc, c.id desc");

        final String orderBy;
        Sort(String orderBy) { this.orderBy = orderBy; }
    }

    record Paging(int page, int size) {
        Paging {
            if (page < 0 || size < 1 || size > 50) {
                throw invalid("Use a nonnegative page and a page size between 1 and 50.");
            }
        }

        long offset() { return (long) page * size; }
    }

    record PostState(UUID postId, boolean liked, boolean bookmarked, Long likeCount, Long commentCount) {}
    record Author(String displayName, String avatarUrl) {}
    record Comment(UUID id, UUID parentId, String body, Visibility status, Author author, Instant createdAt,
                   Instant editedAt, long version, long likeCount, boolean liked, long replyCount,
                   boolean canEdit, boolean canDelete, boolean canReply, boolean canHide, boolean canRestore,
                   boolean canPin, boolean pinned) {}
    record Discussion(List<Comment> items, int page, int size, long total, Comment pinned) {}
    record Bookmark(UUID postId, Instant savedAt, PostEngagementAccess post) {}
    record SavedPosts(List<Bookmark> items, int page, int size, long total) {}

    static ApiProblem missing() {
        return new ApiProblem(HttpStatus.NOT_FOUND, "engagement_not_found", "This engagement resource is unavailable.");
    }

    static ApiProblem invalid(String detail) {
        return new ApiProblem(HttpStatus.BAD_REQUEST, "validation_failed", detail);
    }

    static ApiProblem conflict(String code, String detail) {
        return new ApiProblem(HttpStatus.CONFLICT, code, detail);
    }
}
