package com.creatorhub.billing.subscription;

import com.creatorhub.billing.payment.RecurringBillingReconciliation;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static com.creatorhub.billing.subscription.SubscriptionModels.*;

@RestController
@RequestMapping("/api/v1/users/me")
class MembershipsController {
    private final SubscriptionLifecycle subscriptions;
    private final RecurringBillingReconciliation invoices;

    MembershipsController(SubscriptionLifecycle subscriptions, RecurringBillingReconciliation invoices) {
        this.subscriptions = subscriptions;
        this.invoices = invoices;
    }

    @GetMapping("/memberships")
    ResponseEntity<Page<Entry>> memberships(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) String creatorSlug, @RequestParam(defaultValue = "false") boolean blockingOnly,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return privateResponse(subscriptions.memberships(owner(jwt), creatorSlug, blockingOnly, page, size));
    }

    @GetMapping("/memberships/{membershipId}")
    ResponseEntity<Entry> membership(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID membershipId) {
        return privateResponse(subscriptions.membership(owner(jwt), membershipId));
    }

    @GetMapping("/memberships/{membershipId}/invoices")
    ResponseEntity<Page<Invoice>> invoices(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID membershipId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return privateResponse(subscriptions.invoices(owner(jwt), membershipId, page, size));
    }

    @PostMapping("/memberships/{membershipId}/cancel")
    ResponseEntity<Entry> cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID membershipId) {
        return privateResponse(subscriptions.schedule(owner(jwt), membershipId, true));
    }

    @PostMapping("/memberships/{membershipId}/resume")
    ResponseEntity<Entry> resume(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID membershipId) {
        return privateResponse(subscriptions.schedule(owner(jwt), membershipId, false));
    }

    @PostMapping("/memberships/{membershipId}/refresh")
    ResponseEntity<Entry> refresh(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID membershipId) {
        UUID user = owner(jwt);
        Entry refreshed = subscriptions.refresh(user, membershipId);
        invoices.refreshLatestInvoice(refreshed.checkoutId());
        return privateResponse(subscriptions.membership(user, membershipId));
    }

    @PostMapping("/billing/portal-session")
    ResponseEntity<PortalLink> portal(@AuthenticationPrincipal Jwt jwt) {
        return privateResponse(new PortalLink(subscriptions.portal(owner(jwt))));
    }

    private static UUID owner(Jwt jwt) {
        return UUID.fromString(jwt.getSubject());
    }

    private static <T> ResponseEntity<T> privateResponse(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }

    record PortalLink(String url) {
        @Override public String toString() { return "StripeBillingPortalLink"; }
    }
}
