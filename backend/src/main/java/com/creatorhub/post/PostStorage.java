package com.creatorhub.post;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.creatorhub.creator.CreatorVisibility;
import com.creatorhub.post.PostModels.Audience;
import com.creatorhub.post.PostModels.Post;
import com.creatorhub.post.PostModels.PublicCreator;
import com.creatorhub.post.PostModels.PublicRow;
import com.creatorhub.post.PostModels.Status;
import com.creatorhub.shared.exception.ApiProblem;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Repository
class PostStorage {
    private static final String OWNER_COLUMNS = """
            select id, title, slug, teaser, status, audience, updated_at, first_published_at, published_at, archived_at, version
            from posts
            """;
    private static final String OWNER = " where creator_id = :creator";
    private static final String FOLLOW = """
            exists(select 1 from creator_follows f where f.creator_id = c.id and f.follower_user_id = :viewer)
            """;
    private static final String PUBLIC_SOURCE = """
            from posts p join creator_profiles c on c.id = p.creator_id join users u on u.id = c.user_id
            where p.status = 'PUBLISHED' and p.platform_hidden_at is null and
            """ + CreatorVisibility.published("c", "u");
    private static final String PUBLIC_COLUMNS = """
            select p.id, p.creator_id, p.slug, p.title, p.teaser, p.audience, p.published_at, c.slug as creator_slug,
                c.display_name, c.avatar_media_id, coalesce(c.user_id = :viewer, false) as owner,
            """ + FOLLOW + " as following ";
    private static final String PUBLIC_ORDER = " order by p.published_at desc, p.id desc limit :size offset :offset";
    private static final String PUBLIC_TAG = """
             and exists(select 1 from post_tags pt where pt.post_id = p.id and pt.tag = :tag)
            """;

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    PostStorage(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    Optional<Post> ownerPost(UUID creator, UUID id) {
        return jdbc.sql(OWNER_COLUMNS + OWNER + " and id = :id").param("creator", creator).param("id", id)
                .query((row, index) -> ownerRow(row)).optional();
    }

    List<Post> ownerPosts(UUID creator, Status status, int page, int size) {
        return ownerQuery(OWNER_COLUMNS, creator, status, " order by updated_at desc, id desc limit :size offset :offset")
                .param("size", size).param("offset", (long) page * size).query((row, index) -> ownerRow(row)).list();
    }

    long ownerCount(UUID creator, Status status) {
        return ownerQuery("select count(*) from posts", creator, status, "").query(Long.class).single();
    }

    private JdbcClient.StatementSpec ownerQuery(String columns, UUID creator, Status status, String tail) {
        var statement = jdbc.sql(columns + OWNER + (status == null ? "" : " and status = :status") + tail)
                .param("creator", creator);
        return status == null ? statement : statement.param("status", status.name());
    }

    boolean slugTaken(UUID creator, UUID id, String slug) {
        return jdbc.sql("select exists(select 1 from posts where creator_id = :creator and id <> :id and slug = :slug)")
                .param("creator", creator).param("id", id).param("slug", slug).query(Boolean.class).single();
    }

    void insert(UUID creator, UUID id, String title, String slug, String teaser, Audience audience, JsonNode content,
                Instant now) {
        jdbc.sql("""
                insert into posts (creator_id, id, title, slug, teaser, audience, content, created_at, updated_at)
                values (:creator, :id, :title, :slug, :teaser, :audience, cast(:content as jsonb), :now, :now)
                """).param("creator", creator).param("id", id).param("title", title).param("slug", slug)
                .param("teaser", teaser).param("audience", audience.name()).param("content", json.writeValueAsString(content))
                .param("now", utc(now)).update();
    }

    boolean edit(UUID creator, Post post, String title, String slug, String teaser, Audience audience, JsonNode content,
                 Instant now) {
        return jdbc.sql("""
                update posts set title = :title, slug = :slug, teaser = :teaser, audience = :audience,
                    content = cast(:content as jsonb), version = version + 1, updated_at = greatest(updated_at, :now)
                where creator_id = :creator and id = :id and version = :version
                """).param("creator", creator).param("id", post.id()).param("version", post.version())
                .param("title", title).param("slug", slug).param("teaser", teaser).param("audience", audience.name())
                .param("content", json.writeValueAsString(content)).param("now", utc(now)).update() == 1;
    }

    boolean lifecycle(UUID creator, Post post, Status status, Instant now) {
        return jdbc.sql("""
                update posts set status = :status, version = version + 1, updated_at = greatest(updated_at, :now),
                    first_published_at = case when :status = 'PUBLISHED'
                        then coalesce(first_published_at, greatest(created_at, :now)) else first_published_at end,
                    published_at = case when :status = 'PUBLISHED'
                        then greatest(created_at, published_at, :now) else published_at end,
                    archived_at = case when :status = 'ARCHIVED' then greatest(published_at, :now) else archived_at end
                where creator_id = :creator and id = :id and version = :version
                """).param("creator", creator).param("id", post.id()).param("version", post.version())
                .param("status", status.name()).param("now", utc(now)).update() == 1;
    }

    boolean delete(UUID creator, Post post) {
        return jdbc.sql("delete from posts where creator_id = :creator and id = :id and version = :version")
                .param("creator", creator).param("id", post.id()).param("version", post.version()).update() == 1;
    }

    boolean advanceVersion(UUID creator, Post post, Instant now) {
        return jdbc.sql("""
                update posts set version = version + 1, updated_at = greatest(updated_at, :now)
                where creator_id = :creator and id = :id and version = :version
                """).param("creator", creator).param("id", post.id()).param("version", post.version())
                .param("now", utc(now)).update() == 1;
    }

    JsonNode content(UUID id) {
        String content = jdbc.sql("select content::text from posts where id = :id")
                .param("id", id).query(String.class).single();
        try {
            return RichText.validate(json.readTree(content));
        } catch (JacksonException | ApiProblem exception) {
            throw new IllegalStateException("Stored post content is invalid.");
        }
    }

    Map<UUID, List<String>> tags(List<UUID> postIds) {
        Map<UUID, List<String>> result = new HashMap<>();
        if (!postIds.isEmpty()) {
            jdbc.sql("""
                    select post_id, tag from post_tags where post_id in (:ids) order by post_id, sort_order
                    """).param("ids", postIds).query((row, index) -> {
                        result.computeIfAbsent(row.getObject("post_id", UUID.class), ignored -> new ArrayList<>())
                                .add(row.getString("tag"));
                        return row.getString("tag");
                    }).list();
        }
        result.replaceAll((id, tags) -> List.copyOf(tags));
        return result;
    }

    void replaceTags(UUID id, List<String> tags) {
        jdbc.sql("delete from post_tags where post_id = :id").param("id", id).update();
        for (int position = 0; position < tags.size(); position++) {
            jdbc.sql("insert into post_tags (post_id, tag, sort_order) values (:id, :tag, :position)")
                    .param("id", id).param("tag", tags.get(position)).param("position", position).update();
        }
    }

    List<UUID> tiers(UUID id) {
        return jdbc.sql("select tier_id from post_tiers where post_id = :id order by tier_id")
                .param("id", id).query(UUID.class).list();
    }

    Map<UUID, List<SelectedTier>> selectedTiers(List<UUID> postIds) {
        if (postIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, List<SelectedTier>> selected = new HashMap<>();
        jdbc.sql("""
                select pt.post_id, pt.tier_id, case when t.status = 'PUBLISHED' then t.name end as public_name
                from post_tiers pt join membership_tiers t on t.id = pt.tier_id and t.creator_id = pt.creator_id
                where pt.post_id in (:ids) order by pt.post_id, t.sort_order, pt.tier_id
                """).param("ids", postIds).query((row, index) -> {
                    selected.computeIfAbsent(row.getObject("post_id", UUID.class), ignored -> new ArrayList<>())
                            .add(new SelectedTier(row.getObject("tier_id", UUID.class), row.getString("public_name")));
                    return row.getObject("post_id", UUID.class);
                }).list();
        selected.replaceAll((id, tiers) -> List.copyOf(tiers));
        return selected;
    }

    void replaceTiers(UUID creator, UUID id, List<UUID> tiers) {
        jdbc.sql("delete from post_tiers where post_id = :id").param("id", id).update();
        for (UUID tier : tiers) {
            jdbc.sql("insert into post_tiers (post_id, tier_id, creator_id) values (:id, :tier, :creator)")
                    .param("id", id).param("tier", tier).param("creator", creator).update();
        }
    }

    Optional<PublicRow> publicPost(UUID creator, UUID viewer, String slug, Instant now) {
        return jdbc.sql(PUBLIC_COLUMNS + PUBLIC_SOURCE + " and c.id = :creator and p.slug = :slug")
                .param("creator", creator).param("viewer", viewer, Types.OTHER).param("slug", slug)
                .param("now", utc(now)).query((row, index) -> publicRow(row)).optional();
    }

    List<PublicRow> publicPosts(Collection<UUID> ids, UUID viewer, Instant now) {
        return jdbc.sql(PUBLIC_COLUMNS + PUBLIC_SOURCE + " and p.id in (:ids)")
                .param("ids", ids).param("viewer", viewer, Types.OTHER).param("now", utc(now))
                .query((row, index) -> publicRow(row)).list();
    }

    List<PublicRow> timeline(UUID creator, UUID viewer, String tag, int page, int size, Instant now) {
        return timelineQuery(PUBLIC_COLUMNS, creator, tag, now, PUBLIC_ORDER)
                .param("viewer", viewer, Types.OTHER).param("size", size).param("offset", (long) page * size)
                .query((row, index) -> publicRow(row)).list();
    }

    long timelineCount(UUID creator, String tag, Instant now) {
        return timelineQuery("select count(*) ", creator, tag, now, "").query(Long.class).single();
    }

    private JdbcClient.StatementSpec timelineQuery(String columns, UUID creator, String tag, Instant now, String tail) {
        var statement = jdbc.sql(columns + PUBLIC_SOURCE + " and c.id = :creator" + (tag == null ? "" : PUBLIC_TAG) + tail)
                .param("creator", creator).param("now", utc(now));
        return tag == null ? statement : statement.param("tag", tag);
    }

    List<PublicRow> feed(UUID viewer, int page, int size, Instant now) {
        return feedQuery(PUBLIC_COLUMNS, viewer, now, PUBLIC_ORDER)
                .param("size", size).param("offset", (long) page * size).query((row, index) -> publicRow(row)).list();
    }

    long feedCount(UUID viewer, Instant now) {
        return feedQuery("select count(*) ", viewer, now, "").query(Long.class).single();
    }

    private JdbcClient.StatementSpec feedQuery(String columns, UUID viewer, Instant now, String tail) {
        return jdbc.sql(columns + PUBLIC_SOURCE + " and " + FOLLOW + tail)
                .param("viewer", viewer).param("now", utc(now));
    }

    private static OffsetDateTime utc(Instant time) {
        return time.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        OffsetDateTime value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static Post ownerRow(ResultSet row) throws SQLException {
        return new Post(row.getObject("id", UUID.class), row.getString("title"), row.getString("slug"),
                row.getString("teaser"), Status.valueOf(row.getString("status")), Audience.valueOf(row.getString("audience")),
                instant(row, "updated_at"), instant(row, "first_published_at"), instant(row, "published_at"),
                instant(row, "archived_at"), row.getLong("version"));
    }

    private static PublicRow publicRow(ResultSet row) throws SQLException {
        return new PublicRow(row.getObject("id", UUID.class), row.getObject("creator_id", UUID.class), row.getString("slug"), row.getString("title"),
                row.getString("teaser"), Audience.valueOf(row.getString("audience")), instant(row, "published_at"),
                new PublicCreator(row.getString("creator_slug"), row.getString("display_name"),
                        CreatorVisibility.mediaUrl(row.getObject("avatar_media_id", UUID.class))),
                row.getBoolean("owner"), row.getBoolean("following"));
    }

    record SelectedTier(UUID id, String publicName) {}
}
