package com.creatorhub.engagement;

import com.creatorhub.engagement.EngagementModels.Paging;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Repository
class PostInteractions {
    record Counts(long likes, long comments, boolean liked) {}
    record Saved(UUID postId, Instant savedAt) {}

    private final JdbcClient jdbc;

    PostInteractions(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void lockViewer(UUID viewer) {
        // Post lifecycle writes lock the creator account first. Match that ordering before an insert's user FK check.
        jdbc.sql("select id from users where id = :id for share").param("id", viewer).query(UUID.class).optional();
    }

    void lockPost(UUID id) {
        if (jdbc.sql("select id from posts where id = :id for update").param("id", id).query(UUID.class).optional().isEmpty()) {
            throw EngagementModels.missing();
        }
    }

    Map<UUID, Counts> counts(UUID viewer, Collection<UUID> fullAccess) {
        if (fullAccess.isEmpty()) return Map.of();
        Map<UUID, Counts> result = new HashMap<>();
        jdbc.sql("""
                select p.id,
                    (select count(*) from post_likes l where l.post_id = p.id) as likes,
                    (select count(*) from comments c left join comments parent on parent.id = c.parent_id
                     where c.post_id = p.id and c.status = 'VISIBLE' and c.platform_hidden_at is null
                       and parent.hidden_at is null and parent.platform_hidden_at is null) as comments,
                    exists(select 1 from post_likes l where l.post_id = p.id and l.user_id = :viewer) as liked
                from posts p where p.id in (:ids)
                """).param("ids", fullAccess).param("viewer", viewer, Types.OTHER).query(row -> {
                    result.put(row.getObject("id", UUID.class), new Counts(row.getLong("likes"), row.getLong("comments"),
                            row.getBoolean("liked")));
                });
        return result;
    }

    Set<UUID> bookmarked(UUID viewer, Collection<UUID> posts) {
        if (viewer == null || posts.isEmpty()) return Set.of();
        return jdbc.sql("select post_id from post_bookmarks where user_id = :viewer and post_id in (:ids)")
                .param("viewer", viewer).param("ids", posts).query(UUID.class).set();
    }

    List<Saved> saved(UUID viewer, Paging paging) {
        return jdbc.sql("""
                select post_id, saved_at from post_bookmarks where user_id = :viewer
                order by saved_at desc, post_id desc limit :size offset :offset
                """).param("viewer", viewer).param("size", paging.size()).param("offset", paging.offset())
                .query((row, index) -> new Saved(row.getObject("post_id", UUID.class), Comments.time(row, "saved_at"))).list();
    }

    long savedCount(UUID viewer) {
        return jdbc.sql("select count(*) from post_bookmarks where user_id = :viewer")
                .param("viewer", viewer).query(Long.class).single();
    }

    boolean postLike(UUID viewer, UUID post, boolean liked) {
        String sql = liked ? "insert into post_likes (post_id, user_id) values (:id, :viewer) on conflict do nothing"
                : "delete from post_likes where post_id = :id and user_id = :viewer";
        return jdbc.sql(sql).param("id", post).param("viewer", viewer).update() == 1;
    }

    boolean commentLike(UUID viewer, UUID comment, boolean liked) {
        String sql = liked ? "insert into comment_likes (comment_id, user_id) values (:id, :viewer) on conflict do nothing"
                : "delete from comment_likes where comment_id = :id and user_id = :viewer";
        return jdbc.sql(sql).param("id", comment).param("viewer", viewer).update() == 1;
    }

    void bookmark(UUID viewer, UUID post, boolean saved, Instant now) {
        if (saved) {
            jdbc.sql("""
                    insert into post_bookmarks (user_id, post_id, saved_at) values (:viewer, :id, :now) on conflict do nothing
                    """).param("viewer", viewer).param("id", post).param("now", Comments.timestamp(now)).update();
        } else {
            jdbc.sql("delete from post_bookmarks where user_id = :viewer and post_id = :id")
                    .param("viewer", viewer).param("id", post).update();
        }
    }
}
