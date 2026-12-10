package com.creatorhub.post;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.creatorhub.post.PostAttachments.Attachment;
import com.creatorhub.shared.exception.ApiProblem;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;

final class PostModels {
    private PostModels() {}

    enum Status { DRAFT, PUBLISHED, UNPUBLISHED, ARCHIVED }

    enum Audience { PUBLIC, FOLLOWERS_ONLY, MEMBERS_ONLY, SELECTED_TIERS }

    enum Access { FULL_ACCESS, LOCKED }

    enum Transition { PUBLISH, UNPUBLISH, ARCHIVE }

    record Edit(String title, String slug, String teaser, Audience audience, JsonNode content,
                List<UUID> tierIds, List<String> tags, Long version) {}

    record Post(UUID id, String title, String slug, String teaser, Status status, Audience audience,
                Instant updatedAt, Instant firstPublishedAt, Instant publishedAt, Instant archivedAt, long version) {}

    record PublicRow(UUID id, UUID creatorId, String slug, String title, String teaser, Audience audience, Instant publishedAt,
                     PublicCreator creator, boolean owner, boolean following) {}

    record PublicCreator(String slug, String displayName, String avatarUrl) {}
    record RequiredTier(UUID id, String name) {}

    record Page<T>(List<T> items, int page, int size, long total) {}

    record OwnerSummary(UUID id, String title, String slug, String teaser, Status status, Audience audience,
                        List<String> tags, Instant updatedAt, Instant firstPublishedAt, Instant publishedAt,
                        Instant archivedAt, long version) {
        static OwnerSummary from(Post post, List<String> tags) {
            return new OwnerSummary(post.id(), post.title(), post.slug(), post.teaser(), post.status(), post.audience(),
                    tags, post.updatedAt(), post.firstPublishedAt(), post.publishedAt(), post.archivedAt(), post.version());
        }
    }

    record OwnerDetail(UUID id, String title, String slug, String teaser, Status status, Audience audience,
                       List<String> tags, Instant updatedAt, Instant firstPublishedAt, Instant publishedAt,
                       Instant archivedAt, long version, JsonNode content, List<UUID> tierIds, List<String> readiness,
                       List<Attachment> attachments) {
        static OwnerDetail from(Post post, List<String> tags, JsonNode content, List<UUID> tierIds, List<String> readiness,
                                List<Attachment> attachments) {
            return new OwnerDetail(post.id(), post.title(), post.slug(), post.teaser(), post.status(), post.audience(),
                    tags, post.updatedAt(), post.firstPublishedAt(), post.publishedAt(), post.archivedAt(), post.version(),
                    content, tierIds, readiness, attachments);
        }
    }

    sealed interface PublicDetail permits PublicSummary, FullPost {}

    record PublicSummary(UUID id, String slug, String title, String teaser, Audience audience, Instant publishedAt,
                         List<String> tags, PublicCreator creator, Access access, boolean following,
                         List<RequiredTier> requiredTiers) implements PublicDetail {
        static PublicSummary from(PublicRow row, List<String> tags, Access access, List<RequiredTier> requiredTiers) {
            return new PublicSummary(row.id(), row.slug(), row.title(), row.teaser(), row.audience(), row.publishedAt(),
                    tags, row.creator(), access, row.following(), requiredTiers);
        }

        FullPost withContent(JsonNode content, List<Attachment> attachments) {
            return new FullPost(id, slug, title, teaser, audience, publishedAt, tags, creator, access, following,
                    requiredTiers, content, attachments);
        }
    }

    record FullPost(UUID id, String slug, String title, String teaser, Audience audience, Instant publishedAt,
                    List<String> tags, PublicCreator creator, Access access, boolean following,
                    List<RequiredTier> requiredTiers, JsonNode content, List<Attachment> attachments) implements PublicDetail {}

    static ApiProblem invalid(String detail) {
        return new ApiProblem(HttpStatus.BAD_REQUEST, "validation_failed", detail);
    }

    static ApiProblem conflict(String code, String detail) {
        return new ApiProblem(HttpStatus.CONFLICT, code, detail);
    }

    static ApiProblem missing() {
        return new ApiProblem(HttpStatus.NOT_FOUND, "post_not_found", "This post is unavailable.");
    }

    static ApiProblem missingCreator() {
        return new ApiProblem(HttpStatus.NOT_FOUND, "creator_not_found", "This creator page is unavailable.");
    }
}
