package com.creatorhub.notification;

import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

import static com.creatorhub.notification.NotificationModels.*;

@RestController
@RequestMapping("/api/v1/users/me")
class NotificationController {
    private static final String NOTIFICATIONS = "/notifications";
    private static final String PREFERENCES = "/notification-preferences";
    private static final CacheControl PRIVATE = CacheControl.noStore().cachePrivate();
    private final NotificationInbox inbox;

    NotificationController(NotificationInbox inbox) {
        this.inbox = inbox;
    }

    @GetMapping(NOTIFICATIONS)
    ResponseEntity<Page> list(@AuthenticationPrincipal Jwt jwt,
                              @RequestParam(defaultValue = "0") int page,
                              @RequestParam(defaultValue = "20") int size,
                              @RequestParam(defaultValue = "false") boolean unread,
                              @RequestParam(required = false) Category category) {
        return view(inbox.list(jwt, page, size, unread, category));
    }

    @GetMapping(NOTIFICATIONS + "/unread-count")
    ResponseEntity<Unread> count(@AuthenticationPrincipal Jwt jwt) {
        return view(inbox.unread(jwt));
    }

    @PatchMapping(NOTIFICATIONS + "/{id}/read")
    ResponseEntity<Void> read(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        inbox.read(jwt, id, true);
        return empty();
    }

    @PatchMapping(NOTIFICATIONS + "/{id}/unread")
    ResponseEntity<Void> unread(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        inbox.read(jwt, id, false);
        return empty();
    }

    @PostMapping(NOTIFICATIONS + "/read-all")
    ResponseEntity<Void> readAll(@AuthenticationPrincipal Jwt jwt) {
        inbox.readAll(jwt);
        return empty();
    }

    @GetMapping(PREFERENCES)
    ResponseEntity<List<Preference>> preferences(@AuthenticationPrincipal Jwt jwt) {
        return view(inbox.preferences(jwt));
    }

    @PatchMapping(PREFERENCES)
    ResponseEntity<List<Preference>> updatePreferences(@AuthenticationPrincipal Jwt jwt,
                                                       @RequestBody @Valid PreferencePatch change) {
        return view(inbox.patchPreferences(jwt, change.preferences()));
    }

    private static <T> ResponseEntity<T> view(T result) {
        return ResponseEntity.ok().cacheControl(PRIVATE).body(result);
    }

    private static ResponseEntity<Void> empty() {
        return ResponseEntity.noContent().cacheControl(PRIVATE).build();
    }
}
