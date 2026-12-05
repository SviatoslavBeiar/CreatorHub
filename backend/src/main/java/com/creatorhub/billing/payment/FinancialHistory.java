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
    private static final String HISTORY = """
            FROM stripe_subscriptions s
            JOIN checkout_sessions c ON c.id = s.checkout_id
            LEFT JOIN stripe_initial_payments p ON p.subscription_id = s.id
            WHERE c.subscriber_user_id = :owner
            """;
    private static final String FIELDS = """
            SELECT %s AS id, c.id AS checkout_id, c.tier_price_id, c.status, c.creator_slug, c.creator_name, c.tier_name,
                   coalesce(p.amount_minor, c.amount_minor) AS amount_minor, coalesce(p.currency, c.currency) AS currency,
                   c.billing_interval, c.created_at, c.expires_at, p.paid_at, s.provider_status AS subscription_status,
                   s.initial_payment_status
            """;
    private final JdbcClient jdbc;

    FinancialHistory(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/payments")
    ResponseEntity<Page> payments(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "0") int page,
                                  @RequestParam(defaultValue = "20") int size) {
        return privateResponse(list(UUID.fromString(jwt.getSubject()), page, size, true));
    }

    @GetMapping("/payments/{paymentId}")
    ResponseEntity<Entry> payment(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID paymentId) {
        Entry entry = jdbc.sql(FIELDS.formatted("p.id") + HISTORY + " AND p.id = :payment")
                .param("owner", UUID.fromString(jwt.getSubject())).param("payment", paymentId)
                .query(FinancialHistory::entry).optional().orElseThrow(PaymentProblems::notFound);
        return privateResponse(entry);
    }

    @GetMapping("/memberships")
    ResponseEntity<Page> memberships(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "0") int page,
                                     @RequestParam(defaultValue = "20") int size) {
        return privateResponse(list(UUID.fromString(jwt.getSubject()), page, size, false));
    }

    private Page list(UUID owner, int page, int size, boolean payments) {
        long offset = (long) page * size;
        if (page < 0 || size < 1 || size > 100 || offset > 100_000) {
            throw new ApiProblem(HttpStatus.BAD_REQUEST, "invalid_pagination", "Choose a valid page and page size.");
        }
        String scope = HISTORY + (payments ? " AND p.id IS NOT NULL" : " AND s.initial_payment_status = 'CONFIRMED'");
        String order = payments ? " ORDER BY p.paid_at DESC, p.id DESC" : " ORDER BY c.created_at DESC, s.id DESC";
        List<Entry> items = jdbc.sql(FIELDS.formatted(payments ? "p.id" : "s.id") + scope + order + " LIMIT :size OFFSET :offset")
                .param("owner", owner).param("size", size).param("offset", offset).query(FinancialHistory::entry).list();
        long total = jdbc.sql("SELECT count(*) " + scope).param("owner", owner).query(Long.class).single();
        return new Page(items, total, page, size);
    }

    private static Entry entry(ResultSet row, int ignored) throws SQLException {
        return new Entry(row.getObject("id", UUID.class), row.getObject("checkout_id", UUID.class),
                row.getObject("tier_price_id", UUID.class), row.getString("status"), row.getString("creator_slug"),
                row.getString("creator_name"), row.getString("tier_name"), row.getLong("amount_minor"),
                row.getString("currency"), row.getString("billing_interval"), instant(row, "created_at"),
                instant(row, "expires_at"), instant(row, "paid_at"), row.getString("subscription_status"),
                row.getString("initial_payment_status"));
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
                 Instant expiresAt, Instant paidAt, String subscriptionStatus, String initialPaymentStatus) { }
}
