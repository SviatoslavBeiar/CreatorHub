package com.creatorhub.creator;

import com.creatorhub.creator.CreatorResponses.Page;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class FollowingController {

    private final CreatorAudience audience;

    FollowingController(CreatorAudience audience) {
        this.audience = audience;
    }

    @GetMapping("/api/v1/users/me/following")
    Page following(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "0") int page,
                   @RequestParam(defaultValue = "20") int size) {
        return audience.following(jwt, page, size);
    }
}
