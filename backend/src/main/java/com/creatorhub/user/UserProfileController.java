package com.creatorhub.user;

import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;

import com.creatorhub.shared.exception.ApiProblem;
import com.creatorhub.user.ProfileResponses.PrivateProfile;
import com.creatorhub.user.ProfileResponses.PublicProfile;
import com.creatorhub.user.ProfileResponses.SearchPage;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

@RestController
@RequestMapping("/api/v1/users")
class UserProfileController {
    private static final int PATCH_BODY_LIMIT = 128 * 1024;
    private final UserProfiles profiles;
    private final ObjectReader patchReader;

    UserProfileController(UserProfiles profiles, ObjectMapper json) {
        this.profiles = profiles;
        patchReader = json.reader().with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
                DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    @GetMapping("/me")
    PrivateProfile current(@AuthenticationPrincipal Jwt jwt) {
        return profiles.current(UUID.fromString(jwt.getSubject()));
    }

    @PatchMapping(path = "/me/profile", consumes = MediaType.APPLICATION_JSON_VALUE)
    PrivateProfile patch(@AuthenticationPrincipal Jwt jwt, InputStream input) {
        return profiles.update(UUID.fromString(jwt.getSubject()), readPatch(input));
    }

    @GetMapping({"/{username}", "/by-username/{username}"})
    PublicProfile profile(@PathVariable String username, @AuthenticationPrincipal Jwt viewer) {
        return profiles.publicProfile(username, viewer != null);
    }

    @GetMapping("/search")
    SearchPage search(@RequestParam String q, @RequestParam(defaultValue = "0") int page,
                      @RequestParam(defaultValue = "20") int size, @AuthenticationPrincipal Jwt viewer) {
        return profiles.search(q, page, size, viewer != null);
    }

    private ProfilePatch readPatch(InputStream input) {
        try {
            byte[] body = input.readNBytes(PATCH_BODY_LIMIT + 1);
            if (body.length > PATCH_BODY_LIMIT) {
                throw new ApiProblem(HttpStatus.CONTENT_TOO_LARGE, "profile_patch_too_large", "The profile edit is too large.");
            }
            return ProfilePatch.from(patchReader.readTree(body));
        } catch (IOException | JacksonException exception) {
            throw ProfilePatch.invalid("Provide a valid JSON profile edit with unique fields.");
        }
    }
}
