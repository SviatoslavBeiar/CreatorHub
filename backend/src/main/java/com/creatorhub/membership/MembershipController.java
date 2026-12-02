package com.creatorhub.membership;

import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;

import com.creatorhub.membership.MembershipModels.Interval;
import com.creatorhub.membership.MembershipModels.OwnerTier;
import com.creatorhub.membership.MembershipModels.PriceHistory;
import com.creatorhub.membership.MembershipModels.PublicTiers;
import com.creatorhub.membership.MembershipModels.Workspace;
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
class MembershipController {
    private static final String WORKSPACE = "/me/tiers";
    private static final String TIER = WORKSPACE + "/{tierId}";
    private static final String PRICES = TIER + "/prices";
    private static final int BODY_LIMIT = 32 * 1024;
    private final MembershipService membership;
    private final ObjectReader reader;

    MembershipController(MembershipService membership, ObjectMapper json) {
        this.membership = membership;
        this.reader = json.reader().with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
                DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    @GetMapping(WORKSPACE)
    Workspace workspace(@AuthenticationPrincipal Jwt jwt) {
        return membership.workspace(jwt);
    }

    @PostMapping(path = WORKSPACE, consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    OwnerTier create(@AuthenticationPrincipal Jwt jwt, InputStream input) {
        return membership.create(jwt, MembershipInputs.create(body(input)));
    }

    @GetMapping(TIER)
    OwnerTier detail(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID tierId) {
        return membership.detail(jwt, tierId);
    }

    @PatchMapping(path = TIER, consumes = MediaType.APPLICATION_JSON_VALUE)
    OwnerTier edit(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID tierId, InputStream input) {
        return membership.update(jwt, tierId, MembershipInputs.edit(body(input)));
    }

    @DeleteMapping(TIER)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID tierId) {
        membership.delete(jwt, tierId);
    }

    @PutMapping(path = WORKSPACE + "/order", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void reorder(@AuthenticationPrincipal Jwt jwt, InputStream input) {
        membership.reorder(jwt, MembershipInputs.order(body(input)));
    }

    @GetMapping(PRICES)
    PriceHistory prices(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID tierId) {
        return membership.prices(jwt, tierId);
    }

    @PutMapping(path = PRICES + "/{interval}", consumes = MediaType.APPLICATION_JSON_VALUE)
    PriceHistory setPrice(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID tierId,
                          @PathVariable String interval, InputStream input) {
        return membership.setPrice(jwt, tierId, Interval.fromPath(interval), MembershipInputs.offer(body(input)));
    }

    @DeleteMapping(PRICES + "/{interval}")
    PriceHistory retirePrice(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID tierId,
                             @PathVariable String interval, @RequestParam UUID priceId) {
        return membership.retirePrice(jwt, tierId, Interval.fromPath(interval), priceId);
    }

    @PostMapping(TIER + "/publish")
    OwnerTier publish(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID tierId) {
        return membership.publish(jwt, tierId);
    }

    @PostMapping(TIER + "/unpublish")
    OwnerTier unpublish(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID tierId) {
        return membership.unpublish(jwt, tierId);
    }

    @PostMapping(TIER + "/archive")
    OwnerTier archive(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID tierId) {
        return membership.archive(jwt, tierId);
    }

    @GetMapping("/{slug}/tiers")
    PublicTiers publicTiers(@PathVariable String slug) {
        return membership.publicTiers(slug);
    }

    private JsonNode body(InputStream input) {
        try {
            byte[] body = input.readNBytes(BODY_LIMIT + 1);
            if (body.length > BODY_LIMIT) {
                throw new ApiProblem(HttpStatus.CONTENT_TOO_LARGE, "membership_input_too_large",
                        "The membership request is too large.");
            }
            return reader.readTree(body);
        } catch (IOException | JacksonException exception) {
            throw MembershipModels.invalid("Provide valid JSON with unique fields.");
        }
    }
}
