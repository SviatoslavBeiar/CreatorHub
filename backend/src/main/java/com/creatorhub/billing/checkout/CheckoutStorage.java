package com.creatorhub.billing.checkout;

import com.creatorhub.billing.connect.StripeConnectSettings;
import com.creatorhub.creator.CreatorVisibility;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import static com.creatorhub.billing.checkout.CheckoutModels.*;

@Repository
class CheckoutStorage {
    private static final String SCOPE = " platform_account_id = :platform and environment = 'sandbox' ";
    private final JdbcClient jdbc;
    private final StripeConnectSettings identity;

    CheckoutStorage(JdbcClient jdbc, StripeConnectSettings identity) {
        this.jdbc = jdbc;
        this.identity = identity;
    }

    Optional<Offer> offer(UUID price, Instant now) {
        return jdbc.sql("""
                select p.id, t.id as tier_id, c.id as creator_id, c.user_id, c.slug, c.display_name,
                       t.name as tier_name, p.amount_minor, p.currency, p.billing_interval,
                       (t.status = 'PUBLISHED' and p.retired_at is null and %s) as eligible
                from tier_prices p join membership_tiers t on t.id = p.tier_id and t.creator_id = p.creator_id
                join creator_profiles c on c.id = t.creator_id join users u on u.id = c.user_id
                where p.id = :price
                """.formatted(CreatorVisibility.published("c", "u")))
                .param("price", price).param("now", utc(now)).query((row, i) -> new Offer(row.getObject("id", UUID.class),
                        row.getObject("tier_id", UUID.class), row.getObject("creator_id", UUID.class),
                        row.getObject("user_id", UUID.class), row.getString("slug"), row.getString("display_name"),
                        row.getString("tier_name"), row.getLong("amount_minor"), row.getString("currency"),
                        row.getString("billing_interval"), row.getBoolean("eligible"))).optional();
    }

    Optional<Attempt> active(UUID user, UUID creator) {
        return scoped("select * from checkout_sessions where " + SCOPE + """
                and subscriber_user_id = :user and creator_id = :creator and status not in ('EXPIRED','FAILED')
                and purchase_released_at is null
                for update
                """).param("user", user).param("creator", creator).query(CheckoutStorage::attempt).optional();
    }

    boolean hasActivePurchaseInOtherCurrency(UUID user, String currency) {
        return scoped("select exists(select 1 from checkout_sessions where " + SCOPE + """
                and subscriber_user_id = :user and currency <> :currency and status not in ('EXPIRED','FAILED')
                and purchase_released_at is null)
                """).param("user", user).param("currency", currency).query(Boolean.class).single();
    }

    Optional<Attempt> owned(UUID user, UUID checkout, boolean lock) {
        return scoped("select * from checkout_sessions where " + SCOPE + "and id = :id and subscriber_user_id = :user"
                + (lock ? " for update" : "")).param("id", checkout).param("user", user)
                .query(CheckoutStorage::attempt).optional();
    }

    Attempt reserve(UUID user, Offer offer, String destination, BigDecimal fee, Instant now,
                    String successBase, String cancelBase) {
        UUID id = UUID.randomUUID();
        return scoped("""
                insert into checkout_sessions(id,subscriber_user_id,creator_id,tier_id,tier_price_id,
                    platform_account_id,environment,destination_account_id,creator_slug,creator_name,tier_name,
                    amount_minor,currency,billing_interval,fee_percent,status,success_url,cancel_url,created_at,updated_at)
                values (:id,:user,:creator,:tier,:price,:platform,'sandbox',:destination,:slug,:name,:tierName,
                    :amount,:currency,:interval,:fee,'CREATING',:success,:cancel,:now,:now) returning *
                """).param("id", id).param("user", user).param("creator", offer.creatorId()).param("tier", offer.tierId())
                .param("price", offer.priceId()).param("destination", destination).param("slug", offer.creatorSlug())
                .param("name", offer.creatorName()).param("tierName", offer.tierName()).param("amount", offer.amountMinor())
                .param("currency", offer.currency()).param("interval", offer.interval()).param("fee", fee)
                .param("success", successBase + "?checkoutId=" + id).param("cancel", cancelBase + "?checkoutId=" + id)
                .param("now", utc(now)).query(CheckoutStorage::attempt).single();
    }

    Attempt prepare(Attempt checkout, String customer, String price, Instant now, Instant expires) {
        return scoped("""
                update checkout_sessions set stripe_customer_id = :customer, stripe_price_id = :price,
                    provider_create_started_at = :now, expires_at = :expires, updated_at = :now
                where %s and id = :id and status = 'CREATING' and provider_create_started_at is null returning *
                """.formatted(SCOPE)).param("customer", customer).param("price", price).param("now", utc(now))
                .param("expires", utc(expires)).param("id", checkout.id()).query(CheckoutStorage::attempt).single();
    }

    void attach(Attempt checkout, String session, String status, Instant now) {
        scoped("""
                update checkout_sessions set stripe_session_id = :session, status = :status, updated_at = :now
                where %s and id = :id and status in ('CREATING', 'REQUIRES_RECONCILIATION') and stripe_session_id is null
                """.formatted(SCOPE)).param("session", session).param("status", status).param("now", utc(now))
                .param("id", checkout.id()).update();
    }

    void unresolved(Attempt checkout, Instant now) {
        scoped("""
                update checkout_sessions set status = 'REQUIRES_RECONCILIATION', updated_at = :now
                where %s and id = :id and status in ('CREATING', 'OPEN', 'PROCESSING') and provider_create_started_at is not null
                """.formatted(SCOPE)).param("now", utc(now)).param("id", checkout.id()).update();
    }

    void terminateBeforeStripe(Attempt checkout, Instant now) {
        scoped("""
                update checkout_sessions set status = 'EXPIRED', updated_at = :now
                where %s and id = :id and status = 'CREATING' and provider_create_started_at is null
                """.formatted(SCOPE)).param("now", utc(now)).param("id", checkout.id()).update();
    }

    void claimRefresh(Attempt checkout, Instant now) {
        scoped("update checkout_sessions set last_refresh_at = :now where " + SCOPE + "and id = :id")
                .param("now", utc(now)).param("id", checkout.id()).update();
    }

    ProductMapping reserveProduct(Offer offer, Instant now) {
        scoped("""
                insert into stripe_products(id,tier_id,platform_account_id,environment,creation_name,created_at)
                values (:id,:tier,:platform,'sandbox',:name,:now) on conflict (platform_account_id,environment,tier_id) do nothing
                """).param("id", UUID.randomUUID()).param("tier", offer.tierId()).param("name", offer.tierName())
                .param("now", utc(now)).update();
        return scoped("select * from stripe_products where " + SCOPE + "and tier_id = :tier")
                .param("tier", offer.tierId()).query((row, i) -> new ProductMapping(row.getObject("id", UUID.class),
                        row.getString("stripe_product_id"), row.getString("creation_name"), instant(row, "created_at"))).single();
    }

    Mapping reservePrice(Offer offer, UUID product, Instant now) {
        scoped("""
                insert into stripe_prices(id,tier_id,tier_price_id,stripe_product_mapping_id,platform_account_id,environment,
                    amount_minor,currency,billing_interval,created_at)
                values (:id,:tier,:price,:product,:platform,'sandbox',:amount,:currency,:interval,:now)
                on conflict (platform_account_id,environment,tier_price_id) do nothing
                """).param("id", UUID.randomUUID()).param("tier", offer.tierId()).param("price", offer.priceId())
                .param("product", product).param("amount", offer.amountMinor()).param("currency", offer.currency())
                .param("interval", offer.interval()).param("now", utc(now)).update();
        return scoped("select * from stripe_prices where " + SCOPE + "and tier_price_id = :price")
                .param("price", offer.priceId()).query((row, i) -> mapping(row, "stripe_price_id")).single();
    }

    Mapping reserveCustomer(UUID user, Instant now) {
        scoped("""
                insert into stripe_customers(id,user_id,platform_account_id,environment,created_at)
                values (:id,:user,:platform,'sandbox',:now) on conflict (platform_account_id,environment,user_id) do nothing
                """).param("id", UUID.randomUUID()).param("user", user).param("now", utc(now)).update();
        return scoped("select * from stripe_customers where " + SCOPE + "and user_id = :user")
                .param("user", user).query((row, i) -> mapping(row, "stripe_customer_id")).single();
    }

    void attachProduct(UUID mapping, String product) { attachMapping("stripe_products", "stripe_product_id", mapping, product); }
    void attachPrice(UUID mapping, String price) { attachMapping("stripe_prices", "stripe_price_id", mapping, price); }
    void attachCustomer(UUID mapping, String customer) { attachMapping("stripe_customers", "stripe_customer_id", mapping, customer); }

    private void attachMapping(String table, String column, UUID mapping, String provider) {
        int attached = scoped("update " + table + " set " + column + " = :provider where " + SCOPE
                + "and id = :id and (" + column + " is null or " + column + " = :provider)")
                .param("provider", provider).param("id", mapping).update();
        if (attached != 1) throw CheckoutProblems.reconciliation();
    }

    private JdbcClient.StatementSpec scoped(String sql) {
        return jdbc.sql(sql).param("platform", identity.platformAccountId());
    }

    private static Mapping mapping(ResultSet row, String column) throws SQLException {
        return new Mapping(row.getObject("id", UUID.class), row.getString(column), instant(row, "created_at"));
    }

    private static Attempt attempt(ResultSet row, int i) throws SQLException {
        return new Attempt(row.getObject("id", UUID.class), row.getObject("subscriber_user_id", UUID.class),
                row.getObject("creator_id", UUID.class), row.getObject("tier_id", UUID.class),
                row.getObject("tier_price_id", UUID.class), row.getString("creator_slug"), row.getString("creator_name"),
                row.getString("tier_name"), row.getString("stripe_customer_id"), row.getString("stripe_price_id"),
                row.getString("destination_account_id"), row.getString("stripe_session_id"), row.getLong("amount_minor"),
                row.getString("currency"), row.getString("billing_interval"), row.getBigDecimal("fee_percent"),
                row.getString("status"), row.getString("success_url"), row.getString("cancel_url"), instant(row, "created_at"),
                instant(row, "expires_at"), instant(row, "paid_at"), instant(row, "provider_create_started_at"),
                instant(row, "last_refresh_at"), row.getString("subscription_status"));
    }

    private static OffsetDateTime utc(Instant time) { return OffsetDateTime.ofInstant(time, ZoneOffset.UTC); }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        OffsetDateTime value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
