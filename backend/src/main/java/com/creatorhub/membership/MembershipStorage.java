package com.creatorhub.membership;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.creatorhub.membership.MembershipModels.Currency;
import com.creatorhub.membership.MembershipModels.Interval;
import com.creatorhub.membership.MembershipModels.Offers;
import com.creatorhub.membership.MembershipModels.Price;
import com.creatorhub.membership.MembershipModels.Status;
import com.creatorhub.membership.MembershipModels.Tier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class MembershipStorage {
    private static final String TIER_COLUMNS = """
            select id, name, description, status, sort_order, first_published_at, archived_at
            from membership_tiers
            """;
    private static final String PRICE_COLUMNS = """
            id, billing_interval, amount_minor, currency, version_number, created_at, retired_at
            """;

    private final JdbcClient jdbc;

    MembershipStorage(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<Tier> tier(UUID creator, UUID id) {
        return jdbc.sql(TIER_COLUMNS + "where creator_id = :creator and id = :id")
                .param("creator", creator).param("id", id).query((row, index) -> tier(row)).optional();
    }

    List<Tier> tiers(UUID creator) {
        return jdbc.sql(TIER_COLUMNS + """
                where creator_id = :creator
                order by (status = 'ARCHIVED'), sort_order, id
                """).param("creator", creator).query((row, index) -> tier(row)).list();
    }

    List<Tier> publicTiers(UUID creator) {
        return jdbc.sql(TIER_COLUMNS + """
                where creator_id = :creator and status = 'PUBLISHED'
                order by sort_order, id
                """).param("creator", creator).query((row, index) -> tier(row)).list();
    }

    List<UUID> activeTierIds(UUID creator) {
        return jdbc.sql("select id from membership_tiers where creator_id = ? and status <> 'ARCHIVED'")
                .param(creator).query(UUID.class).list();
    }

    boolean nameInUse(UUID creator, UUID id, String name) {
        return jdbc.sql("""
                select exists(select 1 from membership_tiers
                where creator_id = :creator and id <> :id and status <> 'ARCHIVED' and lower(name) = lower(:name))
                """).param("creator", creator).param("id", id).param("name", name).query(Boolean.class).single();
    }

    void insertTier(UUID creator, UUID id, String name, String description, Instant now) {
        jdbc.sql("""
                insert into membership_tiers
                    (creator_id, id, name, description, status, sort_order, created_at, updated_at)
                select :creator, :id, :name, :description, 'DRAFT', coalesce(max(sort_order) + 1, 0), :now, :now
                from membership_tiers where creator_id = :creator and status <> 'ARCHIVED'
                """).param("creator", creator).param("id", id).param("name", name)
                .param("description", description).param("now", utc(now)).update();
    }

    void editTier(UUID creator, UUID id, String name, String description, Instant now) {
        jdbc.sql("""
                update membership_tiers set name = :name, description = :description, updated_at = greatest(updated_at, :now)
                where creator_id = :creator and id = :id
                """).param("name", name).param("description", description).param("now", utc(now))
                .param("creator", creator).param("id", id).update();
    }

    void changeStatus(UUID creator, UUID id, Status status, Instant now) {
        jdbc.sql("""
                update membership_tiers set status = :status,
                    first_published_at = case when :status = 'PUBLISHED'
                        then coalesce(first_published_at, greatest(created_at, :now)) else first_published_at end,
                    archived_at = case when :status = 'ARCHIVED' then greatest(updated_at, :now) else archived_at end,
                    updated_at = greatest(updated_at, :now)
                where creator_id = :creator and id = :id
                """).param("status", status.name()).param("now", utc(now)).param("creator", creator).param("id", id).update();
    }

    void deleteTier(UUID creator, UUID id) {
        jdbc.sql("delete from membership_tiers where creator_id = ? and id = ?").params(creator, id).update();
    }

    void reorder(UUID creator, List<UUID> order, Instant now) {
        for (int position = 0; position < order.size(); position++) {
            jdbc.sql("""
                    update membership_tiers set sort_order = :position, updated_at = greatest(updated_at, :now)
                    where creator_id = :creator and id = :id and sort_order <> :position
                    """).param("position", position).param("now", utc(now))
                    .param("creator", creator).param("id", order.get(position)).update();
        }
    }

    Map<UUID, List<String>> benefits(List<UUID> tierIds) {
        Map<UUID, List<String>> result = new HashMap<>();
        if (!tierIds.isEmpty()) {
            jdbc.sql("""
                    select tier_id, description from tier_benefits
                    where tier_id in (:tierIds) order by tier_id, sort_order
                    """).param("tierIds", tierIds)
                    .query((row, index) -> Map.entry(row.getObject("tier_id", UUID.class), row.getString("description")))
                    .list().forEach(entry -> result.computeIfAbsent(entry.getKey(), id -> new ArrayList<>()).add(entry.getValue()));
        }
        return result;
    }

    void replaceBenefits(UUID tierId, List<String> benefits, Instant now) {
        jdbc.sql("delete from tier_benefits where tier_id = ?").param(tierId).update();
        for (int position = 0; position < benefits.size(); position++) {
            jdbc.sql("""
                    insert into tier_benefits (tier_id, description, sort_order, created_at, updated_at)
                    values (:tier, :description, :position, :now, :now)
                    """).param("tier", tierId).param("description", benefits.get(position))
                    .param("position", position).param("now", utc(now)).update();
        }
    }

    Optional<Currency> currency(UUID creator) {
        return jdbc.sql("select currency from creator_membership_settings where creator_id = ?")
                .param(creator).query((row, index) -> Currency.valueOf(row.getString("currency"))).optional();
    }

    void setCurrency(UUID creator, Currency currency) {
        jdbc.sql("insert into creator_membership_settings (creator_id, currency) values (?, ?)")
                .params(creator, currency.name()).update();
    }

    Map<UUID, Offers> offers(List<UUID> tierIds) {
        Map<UUID, List<Price>> byTier = new HashMap<>();
        if (!tierIds.isEmpty()) {
            jdbc.sql("select tier_id, " + PRICE_COLUMNS + """
                    from tier_prices where tier_id in (:tierIds) and retired_at is null
                    """).param("tierIds", tierIds)
                    .query((row, index) -> Map.entry(row.getObject("tier_id", UUID.class), price(row)))
                    .list().forEach(entry -> byTier.computeIfAbsent(entry.getKey(), id -> new ArrayList<>()).add(entry.getValue()));
        }
        Map<UUID, Offers> result = new HashMap<>();
        byTier.forEach((id, prices) -> result.put(id, Offers.from(prices)));
        return result;
    }

    List<Price> priceHistory(UUID tierId) {
        return jdbc.sql("select " + PRICE_COLUMNS + """
                from tier_prices where tier_id = :tier
                order by billing_interval, version_number desc
                """).param("tier", tierId).query((row, index) -> price(row)).list();
    }

    boolean hasPriceHistory(UUID tierId) {
        return jdbc.sql("select exists(select 1 from tier_prices where tier_id = ?)")
                .param(tierId).query(Boolean.class).single();
    }

    void createPrice(UUID creator, UUID tierId, Interval interval, long amount, Currency currency, Instant now) {
        jdbc.sql("""
                insert into tier_prices
                    (creator_id, tier_id, billing_interval, amount_minor, currency, version_number, created_at)
                select :creator, :tier, :interval, :amount, :currency, coalesce(max(version_number) + 1, 1), :now
                from tier_prices where tier_id = :tier and billing_interval = :interval
                """).param("creator", creator).param("tier", tierId).param("interval", interval.name())
                .param("amount", amount).param("currency", currency.name()).param("now", utc(now)).update();
    }

    void retirePrice(UUID tierId, UUID priceId, Instant now) {
        jdbc.sql("""
                update tier_prices set retired_at = greatest(created_at, :now)
                where tier_id = :tier and id = :id and retired_at is null
                """).param("tier", tierId).param("id", priceId).param("now", utc(now)).update();
    }

    void retireAllPrices(UUID tierId, Instant now) {
        jdbc.sql("""
                update tier_prices set retired_at = greatest(created_at, :now)
                where tier_id = :tier and retired_at is null
                """).param("tier", tierId).param("now", utc(now)).update();
    }

    private static Tier tier(ResultSet row) throws SQLException {
        return new Tier(row.getObject("id", UUID.class), row.getString("name"), row.getString("description"),
                Status.valueOf(row.getString("status")), row.getInt("sort_order"),
                instant(row, "first_published_at"), instant(row, "archived_at"));
    }

    private static Price price(ResultSet row) throws SQLException {
        return new Price(row.getObject("id", UUID.class), Interval.valueOf(row.getString("billing_interval")),
                row.getLong("amount_minor"), Currency.valueOf(row.getString("currency")), row.getInt("version_number"),
                instant(row, "created_at"), instant(row, "retired_at"));
    }

    private static Instant instant(ResultSet row, String name) throws SQLException {
        OffsetDateTime timestamp = row.getObject(name, OffsetDateTime.class);
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static OffsetDateTime utc(Instant time) {
        return time.atOffset(ZoneOffset.UTC);
    }
}
