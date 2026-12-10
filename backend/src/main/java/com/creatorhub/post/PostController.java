package com.creatorhub.post;

import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;

import com.creatorhub.post.PostAttachments.AttachmentState;
import com.creatorhub.post.PostModels.OwnerDetail;
import com.creatorhub.post.PostModels.OwnerSummary;
import com.creatorhub.post.PostModels.Page;
import com.creatorhub.post.PostModels.PublicDetail;
import com.creatorhub.post.PostModels.PublicSummary;
import com.creatorhub.post.PostModels.Transition;
import com.creatorhub.shared.exception.ApiProblem;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping("/api/v1")
class PostController {
    private static final String WORKSPACE = "/creators/me/posts";
    private static final String OWNED = WORKSPACE + "/{postId}";
    private static final String TIMELINE = "/creators/{creatorSlug}/posts";
    private static final int BODY_LIMIT = 128 * 1024;
    private final PostService posts;
    private final ObjectReader reader;

    PostController(PostService posts) {
        this.posts = posts;
        JsonFactory factory = JsonFactory.builder()
                .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(8).build()).build();
        this.reader = JsonMapper.builder(factory)
                .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .build().reader();
    }

    @GetMapping(WORKSPACE)
    Page<OwnerSummary> workspace(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) String status,
                                @RequestParam(defaultValue = "0") int page, @RequestParam(required = false) Integer size) {
        return posts.workspace(jwt, PostInputs.status(status), page, size);
    }

    @PostMapping(path = WORKSPACE, consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    OwnerDetail create(@AuthenticationPrincipal Jwt jwt, InputStream input) {
        return posts.create(jwt, PostInputs.create(body(input)));
    }

    @GetMapping(OWNED)
    OwnerDetail detail(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID postId) {
        return posts.detail(jwt, postId);
    }

    @GetMapping(OWNED + "/attachments")
    AttachmentState attachments(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID postId) {
        return posts.attachments(jwt, postId);
    }

    @PutMapping(path = OWNED + "/attachments", consumes = MediaType.APPLICATION_JSON_VALUE)
    AttachmentState replaceAttachments(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID postId, InputStream input) {
        return posts.replaceAttachments(jwt, postId, PostAttachments.parse(body(input)));
    }

    @PatchMapping(path = OWNED, consumes = MediaType.APPLICATION_JSON_VALUE)
    OwnerDetail edit(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID postId, InputStream input) {
        return posts.edit(jwt, postId, PostInputs.patch(body(input)));
    }

    @DeleteMapping(OWNED)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID postId, @RequestParam long version) {
        posts.delete(jwt, postId, version);
    }

    @PostMapping(OWNED + "/publish")
    OwnerDetail publish(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID postId, @RequestParam long version) {
        return posts.changeLifecycle(jwt, postId, version, Transition.PUBLISH);
    }

    @PostMapping(OWNED + "/unpublish")
    OwnerDetail unpublish(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID postId, @RequestParam long version) {
        return posts.changeLifecycle(jwt, postId, version, Transition.UNPUBLISH);
    }

    @PostMapping(OWNED + "/archive")
    OwnerDetail archive(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID postId, @RequestParam long version) {
        return posts.changeLifecycle(jwt, postId, version, Transition.ARCHIVE);
    }

    @GetMapping(TIMELINE)
    ResponseEntity<Page<PublicSummary>> timeline(@AuthenticationPrincipal Jwt jwt, @PathVariable String creatorSlug,
                                                 @RequestParam(required = false) String tag, @RequestParam(defaultValue = "0") int page,
                                                 @RequestParam(required = false) Integer size) {
        return privateResponse(posts.timeline(jwt, creatorSlug, tag, page, size));
    }

    @GetMapping(TIMELINE + "/{postSlug}")
    ResponseEntity<PublicDetail> publicPost(@AuthenticationPrincipal Jwt jwt, @PathVariable String creatorSlug,
                                            @PathVariable String postSlug) {
        return privateResponse(posts.publicPost(jwt, creatorSlug, postSlug));
    }

    @GetMapping("/feed/following")
    ResponseEntity<Page<PublicSummary>> feed(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "0") int page,
                                             @RequestParam(required = false) Integer size) {
        return privateResponse(posts.feed(jwt, page, size));
    }

    private static <T> ResponseEntity<T> privateResponse(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(value);
    }

    private JsonNode body(InputStream input) {
        try {
            byte[] body = input.readNBytes(BODY_LIMIT + 1);
            if (body.length > BODY_LIMIT) {
                throw new ApiProblem(HttpStatus.CONTENT_TOO_LARGE, "post_input_too_large", "The post request is too large.");
            }
            return reader.readTree(body);
        } catch (IOException | JacksonException exception) {
            throw PostModels.invalid("Provide valid JSON with unique fields.");
        }
    }
}
