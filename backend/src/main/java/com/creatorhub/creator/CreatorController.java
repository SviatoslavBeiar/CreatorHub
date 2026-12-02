package com.creatorhub.creator;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

import com.creatorhub.creator.CreatorResponses.Category;
import com.creatorhub.creator.CreatorResponses.OnboardingStatus;
import com.creatorhub.creator.CreatorResponses.Overview;
import com.creatorhub.creator.CreatorResponses.OwnerCreator;
import com.creatorhub.creator.CreatorResponses.Page;
import com.creatorhub.creator.CreatorResponses.PublicCreator;
import com.creatorhub.shared.exception.ApiProblem;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

@RestController
@RequestMapping("/api/v1/creators")
class CreatorController {

    private static final int BODY_LIMIT = 128 * 1024;
    private final CreatorProfiles profiles;
    private final CreatorAudience audience;
    private final ObjectReader reader;

    CreatorController(CreatorProfiles profiles, CreatorAudience audience, ObjectMapper json) {
        this.profiles = profiles;
        this.audience = audience;
        this.reader = json.reader().with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
                DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    @GetMapping
    Page discover(@RequestParam(required = false) String q, @RequestParam(required = false) String category,
                  @RequestParam(defaultValue = "recent") String sort, @RequestParam(defaultValue = "0") int page,
                  @RequestParam(defaultValue = "20") int size) {
        return audience.discover(q, category, sort, page, size);
    }

    @GetMapping("/categories")
    List<Category> categories() {
        return audience.categories();
    }

    @GetMapping("/{slug}")
    PublicCreator page(@PathVariable String slug, @AuthenticationPrincipal Jwt viewer) {
        return audience.page(slug, viewer);
    }

    @GetMapping("/me/onboarding-status")
    OnboardingStatus onboardingStatus(@AuthenticationPrincipal Jwt jwt) {
        return profiles.onboardingStatus(jwt);
    }

    @PostMapping(path = "/onboarding", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    OwnerCreator onboard(@AuthenticationPrincipal Jwt jwt, InputStream input) {
        return profiles.onboard(jwt, CreatorInputs.onboarding(body(input)));
    }

    @GetMapping("/me")
    OwnerCreator current(@AuthenticationPrincipal Jwt jwt) {
        return profiles.current(jwt);
    }

    @PatchMapping(path = "/me", consumes = MediaType.APPLICATION_JSON_VALUE)
    OwnerCreator edit(@AuthenticationPrincipal Jwt jwt, InputStream input) {
        return profiles.edit(jwt, CreatorInputs.patch(body(input)));
    }

    @GetMapping("/me/overview")
    Overview overview(@AuthenticationPrincipal Jwt jwt) {
        return profiles.overview(jwt);
    }

    @PostMapping("/me/publish")
    OwnerCreator publish(@AuthenticationPrincipal Jwt jwt) {
        return profiles.publish(jwt);
    }

    @PostMapping("/me/unpublish")
    OwnerCreator unpublish(@AuthenticationPrincipal Jwt jwt) {
        return profiles.unpublish(jwt);
    }

    @PutMapping("/{slug}/follow")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void follow(@PathVariable String slug, @AuthenticationPrincipal Jwt jwt) {
        audience.follow(jwt, slug);
    }

    @DeleteMapping("/{slug}/follow")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void unfollow(@PathVariable String slug, @AuthenticationPrincipal Jwt jwt) {
        audience.unfollow(jwt, slug);
    }

    private JsonNode body(InputStream input) {
        try {
            byte[] body = input.readNBytes(BODY_LIMIT + 1);
            if (body.length > BODY_LIMIT) {
                throw new ApiProblem(HttpStatus.CONTENT_TOO_LARGE, "creator_input_too_large", "The creator request is too large.");
            }
            return reader.readTree(body);
        } catch (IOException | JacksonException exception) {
            throw CreatorProblems.invalid("Provide valid JSON with unique fields.");
        }
    }
}
