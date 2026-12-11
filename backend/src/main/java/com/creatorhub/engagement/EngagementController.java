package com.creatorhub.engagement;

import com.creatorhub.engagement.EngagementModels.Comment;
import com.creatorhub.engagement.EngagementModels.Discussion;
import com.creatorhub.engagement.EngagementModels.Paging;
import com.creatorhub.engagement.EngagementModels.PostState;
import com.creatorhub.engagement.EngagementModels.SavedPosts;
import com.creatorhub.engagement.EngagementModels.Sort;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.InputStream;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
class EngagementController {
    private static final String POST = "/posts/{postId}";
    private static final String COMMENT = "/comments/{commentId}";
    private static final String OWNED_POST = "/creators/me/posts/{postId}";
    private static final CacheControl PRIVATE = CacheControl.noStore().cachePrivate();
    private final Engagement engagement;

    EngagementController(Engagement engagement) {
        this.engagement = engagement;
    }

    @GetMapping("/posts/engagement")
    ResponseEntity<List<PostState>> states(@AuthenticationPrincipal Jwt jwt, @RequestParam("postId") List<UUID> postIds) {
        return privateResponse(engagement.states(jwt, postIds));
    }

    @GetMapping(POST + "/comments")
    ResponseEntity<Discussion> comments(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID postId,
                                        @RequestParam(defaultValue = "0") int page,
                                        @RequestParam(defaultValue = "20") int size,
                                        @RequestParam(defaultValue = "NEWEST") Sort sort) {
        return privateResponse(engagement.discussion(jwt, postId, null, new Paging(page, size), sort));
    }

    @GetMapping(POST + COMMENT + "/replies")
    ResponseEntity<Discussion> replies(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID postId, @PathVariable UUID commentId,
                                       @RequestParam(defaultValue = "0") int page,
                                       @RequestParam(defaultValue = "20") int size,
                                       @RequestParam(defaultValue = "OLDEST") Sort sort) {
        return privateResponse(engagement.discussion(jwt, postId, commentId, new Paging(page, size), sort));
    }

    @PostMapping(path = POST + "/comments", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Comment> create(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID postId, InputStream input) {
        var request = EngagementInput.create(input);
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(PRIVATE)
                .body(engagement.create(jwt, postId, request.id(), request.parentId(), request.body()));
    }

    @PatchMapping(path = COMMENT, consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Comment> edit(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID commentId, InputStream input) {
        var request = EngagementInput.edit(input);
        return privateResponse(engagement.edit(jwt, commentId, request.body(), request.version()));
    }

    @DeleteMapping(COMMENT)
    ResponseEntity<Void> delete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID commentId) {
        engagement.delete(jwt, commentId);
        return empty();
    }

    @PostMapping(OWNED_POST + COMMENT + "/hide")
    ResponseEntity<Void> hide(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID postId, @PathVariable UUID commentId) {
        engagement.moderate(jwt, postId, commentId, true);
        return empty();
    }

    @PostMapping(OWNED_POST + COMMENT + "/restore")
    ResponseEntity<Void> restore(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID postId, @PathVariable UUID commentId) {
        engagement.moderate(jwt, postId, commentId, false);
        return empty();
    }

    @PutMapping(path = OWNED_POST + "/pinned-comment", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> pin(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID postId, InputStream input) {
        engagement.pin(jwt, postId, EngagementInput.pin(input));
        return empty();
    }

    @DeleteMapping(OWNED_POST + "/pinned-comment")
    ResponseEntity<Void> unpin(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID postId) {
        engagement.pin(jwt, postId, null);
        return empty();
    }

    @PutMapping(POST + "/like")
    ResponseEntity<Void> likePost(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID postId) {
        engagement.postLike(jwt, postId, true);
        return empty();
    }

    @DeleteMapping(POST + "/like")
    ResponseEntity<Void> unlikePost(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID postId) {
        engagement.postLike(jwt, postId, false);
        return empty();
    }

    @PutMapping(COMMENT + "/like")
    ResponseEntity<Void> likeComment(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID commentId) {
        engagement.commentLike(jwt, commentId, true);
        return empty();
    }

    @DeleteMapping(COMMENT + "/like")
    ResponseEntity<Void> unlikeComment(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID commentId) {
        engagement.commentLike(jwt, commentId, false);
        return empty();
    }

    @PutMapping(POST + "/bookmark")
    ResponseEntity<Void> bookmark(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID postId) {
        engagement.bookmark(jwt, postId, true);
        return empty();
    }

    @DeleteMapping(POST + "/bookmark")
    ResponseEntity<Void> unbookmark(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID postId) {
        engagement.bookmark(jwt, postId, false);
        return empty();
    }

    @GetMapping("/users/me/bookmarks")
    ResponseEntity<SavedPosts> bookmarks(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "0") int page,
                                         @RequestParam(defaultValue = "20") int size) {
        return privateResponse(engagement.saved(jwt, new Paging(page, size)));
    }

    private static <T> ResponseEntity<T> privateResponse(T value) {
        return ResponseEntity.ok().cacheControl(PRIVATE).body(value);
    }

    private static ResponseEntity<Void> empty() {
        return ResponseEntity.noContent().cacheControl(PRIVATE).build();
    }
}
