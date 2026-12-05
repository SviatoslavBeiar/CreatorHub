package com.creatorhub.billing.checkout;

import com.creatorhub.billing.checkout.CheckoutModels.View;
import com.creatorhub.shared.exception.ApiProblem;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/v1/billing/checkout/sessions")
class CheckoutController {
    private final CheckoutService checkout;

    CheckoutController(CheckoutService checkout) { this.checkout = checkout; }

    @PostMapping
    ResponseEntity<View> start(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody StartRequest request) {
        return noStore(checkout.start(jwt, request.tierPriceId()));
    }

    @GetMapping("/{checkoutId}")
    ResponseEntity<View> read(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID checkoutId) {
        return noStore(checkout.read(jwt, checkoutId));
    }

    @PostMapping("/{checkoutId}/resume")
    ResponseEntity<View> resume(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID checkoutId,
                                @RequestBody(required = false) JsonNode body) {
        requireEmpty(body);
        return noStore(checkout.resume(jwt, checkoutId));
    }

    @PostMapping("/{checkoutId}/refresh")
    ResponseEntity<View> refresh(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID checkoutId,
                                 @RequestBody(required = false) JsonNode body) {
        requireEmpty(body);
        return noStore(checkout.refresh(jwt, checkoutId));
    }

    @PostMapping("/{checkoutId}/expire")
    ResponseEntity<View> expire(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID checkoutId,
                                @RequestBody(required = false) JsonNode body) {
        requireEmpty(body);
        return noStore(checkout.expire(jwt, checkoutId));
    }

    private static void requireEmpty(JsonNode body) {
        if (body != null) throw new ApiProblem(HttpStatus.BAD_REQUEST, "invalid_request", "This operation does not accept a request body.");
    }

    private static ResponseEntity<View> noStore(View value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }

    record StartRequest(@NotNull UUID tierPriceId) {
        @JsonAnySetter
        void rejectUnknownField(String field, JsonNode value) {
            throw new IllegalArgumentException("Only the local tier price ID may be supplied.");
        }
    }
}
