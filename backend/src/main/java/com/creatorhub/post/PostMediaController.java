package com.creatorhub.post;

import java.io.IOException;
import java.util.UUID;

import com.creatorhub.medialibrary.MediaDelivery;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/creators/{creatorSlug}/posts/{postSlug}/media/{attachmentId}")
class PostMediaController {
    private final PostService posts;
    private final MediaDelivery delivery;

    PostMediaController(PostService posts, MediaDelivery delivery) {
        this.posts = posts;
        this.delivery = delivery;
    }

    @GetMapping("/access")
    MediaDelivery.Grant access(@AuthenticationPrincipal Jwt jwt, @PathVariable String creatorSlug,
                               @PathVariable String postSlug, @PathVariable UUID attachmentId,
                               @RequestParam(defaultValue = "original") String variant, HttpServletResponse response) {
        UUID user = jwt == null ? null : UUID.fromString(jwt.getSubject());
        UUID session = jwt == null ? null : UUID.fromString(jwt.getClaimAsString("sid"));
        boolean thumbnail = switch (variant) {
            case "original" -> false;
            case "thumbnail" -> true;
            default -> throw PostModels.invalid("Choose the original or thumbnail variant.");
        };
        var asset = posts.authorizeAttachment(user, session, creatorSlug, postSlug, attachmentId);
        if (thumbnail && !asset.metadata().hasThumbnail()) {
            throw PostModels.missing();
        }
        String path = "/api/v1/creators/" + creatorSlug + "/posts/" + postSlug + "/media/" + attachmentId
                + (thumbnail ? "/thumbnail" : "/content");
        return delivery.issue(path, user, session, response);
    }

    @GetMapping({"/content", "/thumbnail"})
    void content(@PathVariable String creatorSlug, @PathVariable String postSlug, @PathVariable UUID attachmentId,
                 HttpServletRequest request, HttpServletResponse response) throws IOException {
        String path = request.getRequestURI();
        var identity = delivery.identity(path, request);
        var asset = posts.authorizeAttachment(identity.userId(), identity.sessionId(), creatorSlug, postSlug, attachmentId);
        delivery.deliver(asset, path.endsWith("/thumbnail"), request, response);
    }
}
