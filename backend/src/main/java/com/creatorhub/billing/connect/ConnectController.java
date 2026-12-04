package com.creatorhub.billing.connect;

import com.creatorhub.billing.connect.ConnectModels.Summary;
import com.creatorhub.shared.exception.ApiProblem;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/v1/creators/me/monetization")
class ConnectController {
    private final ConnectService connect;

    ConnectController(ConnectService connect) {
        this.connect = connect;
    }

    @GetMapping
    ResponseEntity<Summary> summary(@AuthenticationPrincipal Jwt jwt) {
        return noStore(connect.summary(jwt));
    }

    @PostMapping("/connect")
    ResponseEntity<Summary> connect(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody ConnectRequest request) {
        return noStore(connect.connect(jwt, request.country()));
    }

    @PostMapping("/refresh")
    ResponseEntity<Summary> refresh(@AuthenticationPrincipal Jwt jwt, @RequestBody(required = false) JsonNode body) {
        requireEmpty(body);
        return noStore(connect.refresh(jwt));
    }

    @PostMapping("/onboarding-link")
    ResponseEntity<Link> onboarding(@AuthenticationPrincipal Jwt jwt, @RequestBody(required = false) JsonNode body) {
        requireEmpty(body);
        return noStore(new Link(connect.link(jwt, false)));
    }

    @PostMapping("/dashboard-link")
    ResponseEntity<Link> dashboard(@AuthenticationPrincipal Jwt jwt, @RequestBody(required = false) JsonNode body) {
        requireEmpty(body);
        return noStore(new Link(connect.link(jwt, true)));
    }

    private static void requireEmpty(JsonNode body) {
        if (body != null) {
            throw new ApiProblem(HttpStatus.BAD_REQUEST, "invalid_request", "This operation does not accept a request body.");
        }
    }

    private static <T> ResponseEntity<T> noStore(T response) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
    }

    record ConnectRequest(@NotNull @Pattern(regexp = "[A-Z]{2}") String country) {
        @JsonAnySetter
        void rejectUnknownField(String field, JsonNode value) {
            throw new IllegalArgumentException("Only a country may be supplied.");
        }
    }

    record Link(String url) {
        @Override
        public String toString() {
            return "Link[url=redacted]";
        }
    }
}
