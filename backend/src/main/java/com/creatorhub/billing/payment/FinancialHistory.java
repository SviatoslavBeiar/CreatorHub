package com.creatorhub.billing.payment;

import com.creatorhub.shared.exception.ApiProblem;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/users/me")
class FinancialHistory {
    private static final String OWNED_MEMBERSHIPS = """
            WITH memberships AS (
                SELECT s.id AS membership_id, s.provider_status, s.initial_payment_status, c.id AS checkout_id,
                    c.tier_price_id, c.creator_slug, c.creator_name, c.tier_name, c.billing_interval, c.expires_at
                FROM stripe_subscriptions s JOIN checkout_sessions c ON c.id = s.checkout_id
                WHERE c.subscriber_user_id = :owner
            ), payments AS (
                SELECT p.id, m.membership_id, m.checkout_id, m.tier_price_id, m.creator_slug, m.creator_name,
                    m.tier_name, p.amount_minor, p.currency, m.billing_interval, m.expires_at, p.created_at,
                    p.paid_at, m.provider_status, m.initial_payment_status, 'subscription_create'::varchar AS billing_reason
                FROM memberships m JOIN stripe_initial_payments p ON p.subscription_id = m.membership_id
                UNION ALL
                SELECT p.id, m.membership_id, m.checkout_id, m.tier_price_id, m.creator_slug, m.creator_name,
                    m.tier_name, p.amount_minor, p.currency, m.billing_interval, m.expires_at, p.created_at,
                    p.paid_at, m.provider_status, m.initial_payment_status, i.billing_reason
                FROM memberships m JOIN stripe_invoices i ON i.subscription_id = m.membership_id
                JOIN stripe_recurring_payments p ON p.invoice_id = i.id
            )
            """;
    private final JdbcClient jdbc;

    FinancialHistory(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/payments")
    ResponseEntity<Page> payments(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "0") int page,
                                  @RequestParam(defaultValue = "20") int size) {
        return privateResponse(list(UUID.fromString(jwt.getSubject()), page, size));
    }

    @GetMapping("/payments/{paymentId}")
    ResponseEntity<Entry> payment(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID paymentId) {
        Entry entry = jdbc.sql(OWNED_MEMBERSHIPS + "SELECT * FROM payments WHERE id = :payment")
                .param("owner", UUID.fromString(jwt.getSubject())).param("payment", paymentId)
                .query(FinancialHistory::entry).optional().orElseThrow(PaymentProblems::notFound);
        return privateResponse(entry);
    }

    private Page list(UUID owner, int page, int size) {
        long offset = (long) page * size;
        if (page < 0 || size < 1 || size > 100 || offset > 100_000) {
            throw new ApiProblem(HttpStatus.BAD_REQUEST, "invalid_pagination", "Choose a valid page and page size.");
        }
        List<Entry> items = jdbc.sql(OWNED_MEMBERSHIPS + "SELECT * FROM payments ORDER BY paid_at DESC, id DESC LIMIT :size OFFSET :offset")
                .param("owner", owner).param("size", size).param("offset", offset).query(FinancialHistory::entry).list();
        long total = jdbc.sql(OWNED_MEMBERSHIPS + "SELECT count(*) FROM payments").param("owner", owner).query(Long.class).single();
        return new Page(items, total, page, size);
    }

    private static Entry entry(ResultSet row, int ignored) throws SQLException {
        return new Entry(row.getObject("id", UUID.class), row.getObject("checkout_id", UUID.class),
                row.getObject("tier_price_id", UUID.class), "PAYMENT_CONFIRMED", row.getString("creator_slug"),
                row.getString("creator_name"), row.getString("tier_name"), row.getLong("amount_minor"),
                row.getString("currency"), row.getString("billing_interval"), instant(row, "created_at"),
                instant(row, "expires_at"), instant(row, "paid_at"), row.getString("provider_status"),
                row.getString("initial_payment_status"), row.getObject("membership_id", UUID.class), row.getString("billing_reason"));
    }

    private static Instant instant(ResultSet row, String name) throws SQLException {
        OffsetDateTime value = row.getObject(name, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static <T> ResponseEntity<T> privateResponse(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }

    record Page(List<Entry> items, long total, int page, int size) { }

    record Entry(UUID id, UUID checkoutId, UUID tierPriceId, String status, String creatorSlug, String creatorName,
                 String tierName, long amountMinor, String currency, String billingInterval, Instant createdAt,
                 Instant expiresAt, Instant paidAt, String subscriptionStatus, String initialPaymentStatus,
                 UUID membershipId, String billingReason) { }
}
