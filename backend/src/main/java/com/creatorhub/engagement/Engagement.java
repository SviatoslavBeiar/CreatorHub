package com.creatorhub.engagement;

import com.creatorhub.engagement.Comments.Ref;
import com.creatorhub.engagement.EngagementModels.Bookmark;
import com.creatorhub.engagement.EngagementModels.Comment;
import com.creatorhub.engagement.EngagementModels.Discussion;
import com.creatorhub.engagement.EngagementModels.Paging;
import com.creatorhub.engagement.EngagementModels.PostState;
import com.creatorhub.engagement.EngagementModels.SavedPosts;
import com.creatorhub.engagement.EngagementModels.Sort;
import com.creatorhub.engagement.EngagementModels.Visibility;
import com.creatorhub.engagement.EngagementRateLimit.Action;
import com.creatorhub.post.PostEngagement;
import com.creatorhub.post.PostEngagementAccess;
import com.creatorhub.shared.exception.ApiProblem;
import com.creatorhub.shared.outbox.DomainOutbox;
import com.creatorhub.shared.outbox.DomainOutbox.Kind;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static com.creatorhub.engagement.EngagementModels.conflict;
import static com.creatorhub.engagement.EngagementModels.invalid;
import static com.creatorhub.engagement.EngagementModels.missing;

@Service
class Engagement {
    private final PostEngagement posts;
    private final Comments comments;
    private final PostInteractions interactions;
    private final EngagementRateLimit limits;
    private final Clock clock;
    private final DomainOutbox outbox;

    Engagement(PostEngagement posts, Comments comments, PostInteractions interactions, EngagementRateLimit limits, Clock clock,
               DomainOutbox outbox) {
        this.posts = posts;
        this.comments = comments;
        this.interactions = interactions;
        this.limits = limits;
        this.clock = clock;
        this.outbox = outbox;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<PostState> states(Jwt jwt, List<UUID> postIds) {
        if (postIds.isEmpty() || postIds.size() > 50 || postIds.stream().anyMatch(Objects::isNull)) {
            throw invalid("Request between 1 and 50 valid post identifiers.");
        }
        var access = posts.engagementPosts(jwt, postIds);
        UUID viewer = viewerId(jwt);
        var readable = access.values().stream().filter(PostEngagementAccess::fullAccess).map(PostEngagementAccess::id).toList();
        var counts = interactions.counts(viewer, readable);
        var bookmarks = interactions.bookmarked(viewer, access.keySet());
        return postIds.stream().distinct().filter(access::containsKey).map(id -> {
            var count = counts.get(id);
            return new PostState(id, count != null && count.liked(), bookmarks.contains(id), count == null ? null : count.likes(),
                    count == null ? null : count.comments());
        }).toList();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Discussion discussion(Jwt jwt, UUID post, UUID parent, Paging paging, Sort sort) {
        var access = post(jwt, post, true);
        if (parent != null && !commentOn(post, parent).canReadReplies()) throw missing();
        return comments.list(post, parent, viewerId(jwt), access.owner(), paging, sort, clock.instant());
    }

    @Transactional
    public Comment create(Jwt jwt, UUID post, UUID id, UUID parent, String body) {
        UUID viewer = limitedViewer(jwt, Action.WRITE_COMMENT);
        var access = lockPost(jwt, post, true);
        var existing = comments.find(id);
        if (existing.isEmpty()) {
            if (parent != null && !commentOn(post, parent).openThread()) throw missing();
            var at = clock.instant();
            if (comments.insert(id, post, viewer, parent, body, at)) {
                outbox.append(parent == null ? Kind.COMMENT_CREATED : Kind.COMMENT_REPLY_CREATED,
                        id, viewer, post, null, id.toString(), at);
                return comments.view(id, viewer, access.owner(), clock.instant());
            }
        }
        var prior = existing.orElseGet(() -> reference(id));
        if (!viewer.equals(prior.authorId()) || !post.equals(prior.postId()) || !Objects.equals(parent, prior.parentId())) {
            throw conflict("comment_id_conflict", "This comment request identifier is already in use.");
        }
        if (prior.hiddenParent()) throw missing();
        return comments.view(id, viewer, access.owner(), clock.instant());
    }

    @Transactional
    public Comment edit(Jwt jwt, UUID comment, String body, long version) {
        UUID viewer = limitedViewer(jwt, Action.WRITE_COMMENT);
        var initial = authored(viewer, comment);
        var access = lockPost(jwt, initial.postId(), true);
        if (!authored(viewer, comment).visible()) throw missing();
        if (!comments.edit(comment, viewer, body, version, clock.instant())) {
            throw conflict("comment_version_conflict", "This comment changed. Reload it before saving your edit.");
        }
        return comments.view(comment, viewer, access.owner(), clock.instant());
    }

    @Transactional
    public void delete(Jwt jwt, UUID comment) {
        UUID viewer = limitedViewer(jwt, Action.WRITE_COMMENT);
        var own = authored(viewer, comment);
        interactions.lockPost(own.postId());
        comments.delete(comment, viewer, clock.instant());
    }

    @Transactional
    public void moderate(Jwt jwt, UUID post, UUID comment, boolean hidden) {
        limitedViewer(jwt, Action.MODERATE);
        lockOwnedPost(jwt, post);
        var target = commentOn(post, comment);
        if (target.status() == Visibility.DELETED || target.hiddenParent()) throw missing();
        comments.moderate(comment, hidden, clock.instant());
    }

    @Transactional
    public void pin(Jwt jwt, UUID post, UUID comment) {
        limitedViewer(jwt, Action.MODERATE);
        lockOwnedPost(jwt, post);
        if (comment != null && !commentOn(post, comment).openThread()) throw missing();
        comments.pin(post, comment);
    }

    @Transactional
    public void postLike(Jwt jwt, UUID post, boolean liked) {
        UUID viewer = limitedViewer(jwt, Action.REACT);
        if (liked) lockPost(jwt, post, true);
        if (interactions.postLike(viewer, post, liked) && liked) {
            outbox.append(Kind.POST_LIKED, post, viewer, null, null, post + ":" + viewer, clock.instant());
        }
    }

    @Transactional
    public void commentLike(Jwt jwt, UUID comment, boolean liked) {
        UUID viewer = limitedViewer(jwt, Action.REACT);
        if (!liked) {
            interactions.commentLike(viewer, comment, false);
            return;
        }
        lockPost(jwt, reference(comment).postId(), true);
        Ref target = reference(comment);
        if (!target.visible()) throw missing();
        if (interactions.commentLike(viewer, comment, true)) {
            outbox.append(Kind.COMMENT_LIKED, comment, viewer, target.postId(), null,
                    comment + ":" + viewer, clock.instant());
        }
    }

    @Transactional
    public void bookmark(Jwt jwt, UUID post, boolean saved) {
        UUID viewer = limitedViewer(jwt, Action.BOOKMARK);
        if (saved) lockPost(jwt, post, false);
        interactions.bookmark(viewer, post, saved, clock.instant());
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SavedPosts saved(Jwt jwt, Paging paging) {
        UUID viewer = posts.requireEngagementViewer(jwt);
        var saved = interactions.saved(viewer, paging);
        var access = posts.engagementPosts(jwt, saved.stream().map(PostInteractions.Saved::postId).toList());
        var items = saved.stream().map(item -> new Bookmark(item.postId(), item.savedAt(), access.get(item.postId()))).toList();
        return new SavedPosts(items, paging.page(), paging.size(), interactions.savedCount(viewer));
    }

    private PostEngagementAccess post(Jwt jwt, UUID post, boolean full) {
        var access = posts.engagementPosts(jwt, List.of(post)).get(post);
        if (access == null || full && !access.fullAccess()) throw missing();
        return access;
    }

    private PostEngagementAccess lockPost(Jwt jwt, UUID post, boolean full) {
        post(jwt, post, full);
        interactions.lockPost(post);
        return post(jwt, post, full);
    }

    private void lockOwnedPost(Jwt jwt, UUID post) {
        if (!post(jwt, post, true).owner()) throw missing();
        interactions.lockPost(post);
        if (!post(jwt, post, true).owner()) throw missing();
    }

    private Ref reference(UUID comment) {
        return comments.find(comment).orElseThrow(EngagementModels::missing);
    }

    private Ref authored(UUID viewer, UUID comment) {
        var ref = reference(comment);
        if (!ref.authorId().equals(viewer)) throw missing();
        return ref;
    }

    private Ref commentOn(UUID post, UUID comment) {
        var found = reference(comment);
        if (!found.postId().equals(post)) throw missing();
        return found;
    }

    private UUID limitedViewer(Jwt jwt, Action action) {
        UUID viewer = viewerId(jwt);
        if (viewer == null) {
            throw new ApiProblem(HttpStatus.UNAUTHORIZED, "invalid_session", "A valid session is required.");
        }
        limits.check(viewer, action);
        interactions.lockViewer(viewer);
        return posts.requireEngagementViewer(jwt);
    }

    private static UUID viewerId(Jwt jwt) {
        return jwt == null ? null : UUID.fromString(jwt.getSubject());
    }
}
