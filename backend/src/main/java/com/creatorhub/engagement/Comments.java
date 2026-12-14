package com.creatorhub.engagement;

import com.creatorhub.engagement.EngagementModels.Author;
import com.creatorhub.engagement.EngagementModels.Comment;
import com.creatorhub.engagement.EngagementModels.Discussion;
import com.creatorhub.engagement.EngagementModels.Paging;
import com.creatorhub.engagement.EngagementModels.Sort;
import com.creatorhub.engagement.EngagementModels.Visibility;
import com.creatorhub.user.ProfileAccess;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Repository
class Comments {
    private static final String VISIBLE_REPLIES = """
            from comments reply where reply.post_id = c.post_id and reply.parent_id = c.id
              and reply.status = 'VISIBLE' and reply.platform_hidden_at is null
            """;
    private static final String ROOTS = """
            where c.post_id = :post and c.parent_id is null and not c.pinned and c.platform_hidden_at is null
              and (c.status = 'VISIBLE' or (c.status = 'HIDDEN' and :owner)
                   or (c.status = 'DELETED' and c.hidden_at is null and exists (select 1
            """ + VISIBLE_REPLIES + ")))";
    private static final String REPLIES = """
            where c.post_id = :post and c.parent_id = :parent and c.platform_hidden_at is null
              and (c.status = 'VISIBLE' or (c.status = 'HIDDEN' and :owner))
            """;
    private static final String PROJECTION = """
            select c.id, c.parent_id, c.status, c.author_id, c.created_at, c.edited_at, c.version, c.pinned,
              case when c.status = 'VISIBLE' then c.body end as body,
              author.display_name, author.avatar_id,
              case when c.status = 'VISIBLE' then
                (select count(*) from comment_likes l where l.comment_id = c.id)
                else 0 end as like_count,
              c.status = 'VISIBLE' and exists (select 1 from comment_likes l where l.comment_id = c.id
                and l.user_id = :viewer) as liked,
              case when c.status <> 'HIDDEN' and c.parent_id is null then (select count(*) %s)
                else 0 end as reply_count
            from comments c
            left join lateral (
                select p.display_name, p.avatar_id from user_profiles p join users u on u.id = p.user_id
                where p.user_id = c.author_id and %s and %s
            ) author on c.status = 'VISIBLE'
            """.formatted(VISIBLE_REPLIES, ProfileAccess.ACTIVE_ACCOUNT, ProfileAccess.VISIBLE_PROFILE);

    record Ref(UUID id, UUID postId, UUID authorId, UUID parentId, Visibility status,
               boolean hiddenBranch, boolean hiddenParent, boolean visibleReplies) {
        boolean visible() { return status == Visibility.VISIBLE && !hiddenParent; }
        boolean openThread() { return parentId == null && status == Visibility.VISIBLE && !hiddenBranch; }
        boolean canReadReplies() {
            return parentId == null && !hiddenBranch && (status == Visibility.VISIBLE || status == Visibility.DELETED && visibleReplies);
        }
    }

    private final JdbcClient jdbc;

    Comments(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<Ref> find(UUID id) {
        return jdbc.sql("""
                select c.id, c.post_id, c.author_id, c.parent_id, c.status,
                       (c.hidden_at is not null or c.platform_hidden_at is not null) as hidden_branch,
                       (c.platform_hidden_at is not null or parent.hidden_at is not null
                         or parent.platform_hidden_at is not null) as hidden_parent,
                       exists (select 1 %s) as visible_replies
                from comments c left join comments parent on parent.id = c.parent_id where c.id = :id
                """.formatted(VISIBLE_REPLIES)).param("id", id).query((row, index) -> {
                    return new Ref(id, row.getObject("post_id", UUID.class), row.getObject("author_id", UUID.class),
                            row.getObject("parent_id", UUID.class), Visibility.valueOf(row.getString("status")),
                            row.getBoolean("hidden_branch"), row.getBoolean("hidden_parent"), row.getBoolean("visible_replies"));
                }).optional();
    }

    Discussion list(UUID post, UUID parent, UUID viewer, boolean owner, Paging paging, Sort sort, Instant now) {
        String scope = parent == null ? ROOTS : REPLIES;
        var items = query(PROJECTION + scope + " order by " + sort.orderBy + " limit :size offset :offset", viewer, now)
                .param("post", post).param("parent", parent, Types.OTHER).param("owner", owner)
                .param("size", paging.size()).param("offset", paging.offset()).query((row, index) -> view(row, viewer, owner)).list();
        long total = jdbc.sql("select count(*) from comments c " + scope).param("post", post).param("parent", parent, Types.OTHER)
                .param("owner", owner).query(Long.class).single();
        Comment pinned = parent == null && paging.page() == 0 ? query(PROJECTION
                        + " where c.post_id = :post and c.pinned and c.platform_hidden_at is null",
                viewer, now).param("post", post).query((row, index) -> view(row, viewer, owner)).optional().orElse(null) : null;
        return new Discussion(items, paging.page(), paging.size(), total, pinned);
    }

    Comment view(UUID id, UUID viewer, boolean owner, Instant now) {
        return query(PROJECTION + """
                where c.id = :id and c.platform_hidden_at is null
                  and not exists(select 1 from comments parent
                                 where parent.id = c.parent_id and parent.platform_hidden_at is not null)
                """, viewer, now).param("id", id)
                .query((row, index) -> view(row, viewer, owner)).optional().orElseThrow(EngagementModels::missing);
    }

    boolean insert(UUID id, UUID post, UUID viewer, UUID parent, String body, Instant now) {
        return jdbc.sql("""
                insert into comments (id, post_id, author_id, parent_id, body, created_at)
                values (:id, :post, :viewer, :parent, :body, :now) on conflict (id) do nothing
                """).param("id", id).param("post", post).param("viewer", viewer).param("parent", parent, Types.OTHER)
                .param("body", body).param("now", timestamp(now)).update() == 1;
    }

    boolean edit(UUID id, UUID viewer, String body, long version, Instant now) {
        return jdbc.sql("""
                update comments set body = :body, edited_at = greatest(created_at, edited_at, :now), version = version + 1
                where id = :id and author_id = :viewer and status = 'VISIBLE'
                    and platform_hidden_at is null and version = :version
                """).param("id", id).param("viewer", viewer).param("body", body).param("version", version)
                .param("now", timestamp(now)).update() == 1;
    }

    void delete(UUID id, UUID viewer, Instant now) {
        jdbc.sql("""
                update comments set body = null, status = 'DELETED', pinned = false,
                    deleted_at = greatest(created_at, edited_at, :now), version = version + 1
                where id = :id and author_id = :viewer and status <> 'DELETED'
                """).param("id", id).param("viewer", viewer).param("now", timestamp(now)).update();
    }

    void moderate(UUID id, boolean hidden, Instant now) {
        jdbc.sql("""
                update comments set status = :next, hidden_at = case when :hidden then greatest(created_at, :now) end,
                    pinned = false, version = version + 1 where id = :id and status = :previous
                """).param("id", id).param("hidden", hidden).param("now", timestamp(now))
                .param("next", hidden ? "HIDDEN" : "VISIBLE").param("previous", hidden ? "VISIBLE" : "HIDDEN").update();
    }

    void pin(UUID post, UUID comment) {
        jdbc.sql("update comments set pinned = false where post_id = :post and pinned and id is distinct from :id")
                .param("post", post).param("id", comment, Types.OTHER).update();
        if (comment != null) {
            jdbc.sql("update comments set pinned = true where post_id = :post and id = :id and not pinned")
                    .param("post", post).param("id", comment).update();
        }
    }

    private JdbcClient.StatementSpec query(String sql, UUID viewer, Instant now) {
        return jdbc.sql(sql).param("viewer", viewer, Types.OTHER).param("now", timestamp(now)).param("registered", viewer != null);
    }

    private static Comment view(ResultSet row, UUID viewer, boolean owner) throws SQLException {
        var status = Visibility.valueOf(row.getString("status"));
        var parent = row.getObject("parent_id", UUID.class);
        boolean visible = status == Visibility.VISIBLE;
        boolean authorship = Objects.equals(viewer, row.getObject("author_id", UUID.class));
        var author = new Author(Objects.requireNonNullElse(row.getString("display_name"), "Community member"),
                ProfileAccess.mediaUrl(row.getObject("avatar_id", UUID.class)));
        return new Comment(row.getObject("id", UUID.class), parent, row.getString("body"), status, author,
                time(row, "created_at"), visible ? time(row, "edited_at") : null, row.getLong("version"),
                row.getLong("like_count"), row.getBoolean("liked"), row.getLong("reply_count"), visible && authorship,
                authorship && status != Visibility.DELETED, visible && parent == null && viewer != null,
                visible && owner, status == Visibility.HIDDEN && owner, visible && parent == null && owner,
                row.getBoolean("pinned"));
    }

    static OffsetDateTime timestamp(Instant now) {
        return now.atOffset(ZoneOffset.UTC);
    }

    static Instant time(ResultSet row, String name) throws SQLException {
        var value = row.getObject(name, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
