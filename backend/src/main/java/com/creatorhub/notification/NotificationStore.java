package com.creatorhub.notification;

import com.creatorhub.shared.outbox.DomainOutbox.Kind;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.creatorhub.notification.NotificationModels.*;

@Repository
class NotificationStore {
    private static final String EVENT = """
            e.id as source_id, e.kind, e.schema_version, e.resource_id, e.actor_id, e.related_id,
            e.recipient_id as source_recipient, e.occurred_at, e.fanout_after
            """;
    private final JdbcClient jdbc;

    NotificationStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    List<Entry> list(UUID owner, int page, int size, boolean unread, Category category) {
        return timelines("select n.id,n.created_at,n.read_at," + EVENT, owner, unread, category,
                " order by n.created_at desc,n.id desc limit :size offset :offset")
                .param("size", size).param("offset", (long) page * size)
                .query((row, index) -> new Entry(uuid(row, "id"), event(row), instant(row, "created_at"), instant(row, "read_at"))).list();
    }

    long count(UUID owner, boolean unread, Category category) {
        return timelines("select count(*)", owner, unread, category, "").query(Long.class).single();
    }

    private JdbcClient.StatementSpec timelines(String columns, UUID owner, boolean unread, Category category, String tail) {
        var statement = jdbc.sql(columns + " from notifications n join outbox_events e on e.id = n.event_id where n.recipient_id = :owner"
                        + (unread ? " and n.read_at is null" : "") + (category == null ? "" : " and n.category = :category") + tail)
                .param("owner", owner);
        return category == null ? statement : statement.param("category", category.name());
    }

    void setRead(UUID owner, UUID id, boolean read) {
        var updated = jdbc.sql("""
                update notifications set read_at = case when :read then coalesce(read_at, greatest(created_at, statement_timestamp())) end
                where recipient_id = :owner and id = :id
                """).param("owner", owner).param("id", id).param("read", read).update();
        if (updated == 0) throw missing();
    }

    void readAll(UUID owner) {
        jdbc.sql("""
                update notifications set read_at = statement_timestamp()
                where recipient_id = :owner and read_at is null and created_at <= statement_timestamp()
                """).param("owner", owner).update();
    }

    List<Preference> preferences(UUID owner) {
        return jdbc.sql("select kind,channel,enabled from notification_preferences where recipient_id = :owner").param("owner", owner)
                .query((row, index) -> new Preference(Kind.valueOf(row.getString("kind")), Channel.valueOf(row.getString("channel")),
                        row.getBoolean("enabled"))).list();
    }

    boolean enabled(UUID recipient, Kind kind, Channel channel) {
        return jdbc.sql("select enabled from notification_preferences where recipient_id = :recipient and kind = :kind and channel = :channel")
                .param("recipient", recipient).param("kind", kind.name()).param("channel", channel.name())
                .query(Boolean.class).optional().orElse(channel == Channel.IN_APP);
    }

    void preference(UUID owner, Preference preference) {
        jdbc.sql("""
                insert into notification_preferences (recipient_id,kind,channel,enabled) values (:owner,:kind,:channel,:enabled)
                on conflict (recipient_id,kind,channel) do update set enabled = excluded.enabled, updated_at = clock_timestamp()
                """).param("owner", owner).param("kind", preference.kind().name()).param("channel", preference.channel().name())
                .param("enabled", preference.enabled()).update();
    }

    void create(UUID recipient, Event event, Kind kind, boolean inApp, boolean email) {
        if (inApp) {
            jdbc.sql("""
                    insert into notifications (id,recipient_id,event_id,category) values (:id,:recipient,:event,:category)
                    on conflict (recipient_id,event_id) do nothing
                    """).param("id", UUID.randomUUID()).param("recipient", recipient).param("event", event.id())
                    .param("category", category(kind).name()).update();
        }
        if (email) {
            jdbc.sql("""
                    insert into notification_deliveries (id,recipient_id,event_id,channel,next_attempt_at)
                    values (:id,:recipient,:event,'EMAIL',clock_timestamp())
                    on conflict (recipient_id,event_id,channel) do nothing
                    """).param("id", UUID.randomUUID()).param("recipient", recipient).param("event", event.id()).update();
        }
    }

    Optional<Claim> claim(boolean email) {
        String table = table(email);
        return jdbc.sql("""
                with candidate as (
                    select id from %1$s
                    where (state = 'PENDING' and next_attempt_at <= clock_timestamp())
                        or (state = 'PROCESSING' and lease_until <= clock_timestamp())
                    order by case when state = 'PROCESSING' then lease_until else next_attempt_at end, id
                    limit 1 for update skip locked
                )
                update %1$s a set state = 'PROCESSING', attempts = a.attempts + 1,
                    lease_id = :lease, lease_until = clock_timestamp() + interval '2 minutes'
                from candidate where a.id = candidate.id
                returning a.id,a.lease_id,a.attempts
                """.formatted(table)).param("lease", UUID.randomUUID())
                .query((row, index) -> new Claim(uuid(row, "id"), uuid(row, "lease_id"), row.getInt("attempts"))).optional();
    }

    Optional<Event> event(Claim claim) {
        return matching("select " + EVENT + " from outbox_events e where e.id = :id and e.lease_id = :lease for update", claim)
                .query((row, index) -> event(row)).optional();
    }

    Optional<Delivery> delivery(Claim claim) {
        return matching("select d.recipient_id," + EVENT + " from notification_deliveries d join outbox_events e on e.id = d.event_id"
                + " where d.id = :id and d.lease_id = :lease", claim)
                .query((row, index) -> new Delivery(uuid(row, "recipient_id"), event(row))).optional();
    }

    void advance(Claim claim, UUID after) {
        matching("""
                update outbox_events set state = 'PENDING', lease_id = null, lease_until = null,
                    fanout_after = :after, attempts = 0, next_attempt_at = clock_timestamp(), failure_code = null
                where id = :id and lease_id = :lease
                """, claim).param("after", after).update();
    }

    void complete(boolean email, Claim claim, String state, String code) {
        matching("update " + table(email) + " set state = :state, lease_id = null, lease_until = null,"
                + " completed_at = clock_timestamp(), failure_code = :code where id = :id and lease_id = :lease", claim)
                .param("state", state).param("code", code, Types.VARCHAR).update();
    }

    void retry(boolean email, Claim claim, String code, Duration delay) {
        matching("update " + table(email) + " set state = 'PENDING', lease_id = null, lease_until = null,"
                + " next_attempt_at = clock_timestamp() + :seconds * interval '1 second', failure_code = :code"
                + " where id = :id and lease_id = :lease", claim).param("seconds", delay.toSeconds()).param("code", code).update();
    }

    void cleanup(int days) {
        jdbc.sql("""
                with expired as (select id from notifications where created_at < clock_timestamp() - :days * interval '1 day'
                                 order by created_at,id limit 1000 for update skip locked)
                delete from notifications n using expired where n.id = expired.id
                """).param("days", days).update();
    }

    private JdbcClient.StatementSpec matching(String sql, Claim claim) {
        return jdbc.sql(sql).param("id", claim.id()).param("lease", claim.lease());
    }

    private static String table(boolean email) { return email ? "notification_deliveries" : "outbox_events"; }

    private static Event event(ResultSet row) throws SQLException {
        return new Event(uuid(row, "source_id"), row.getString("kind"), row.getInt("schema_version"), uuid(row, "resource_id"),
                uuid(row, "actor_id"), uuid(row, "related_id"), uuid(row, "source_recipient"), instant(row, "occurred_at"), uuid(row, "fanout_after"));
    }

    static UUID uuid(ResultSet row, String name) throws SQLException { return row.getObject(name, UUID.class); }

    static Instant instant(ResultSet row, String name) throws SQLException {
        var value = row.getObject(name, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
