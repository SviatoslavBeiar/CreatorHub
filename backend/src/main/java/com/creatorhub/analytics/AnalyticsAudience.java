package com.creatorhub.analytics;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.creatorhub.analytics.AnalyticsFinance.utc;
import static com.creatorhub.analytics.AnalyticsModels.*;

@Repository
class AnalyticsAudience {
    static final int TIER_LIMIT = 200;
    private final JdbcClient jdbc;

    AnalyticsAudience(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    List<TierIdentity> tiers(UUID creator) {
        return jdbc.sql("""
                SELECT id, name, status FROM membership_tiers WHERE creator_id = :creator
                ORDER BY (status = 'ARCHIVED'), archived_at DESC NULLS LAST, sort_order, id
                LIMIT :limit
                """).param("creator", creator).param("limit", TIER_LIMIT + 1)
                .query((row, ignored) -> new TierIdentity(row.getObject("id", UUID.class), row.getString("name"),
                        row.getString("status"))).list();
    }

    List<String> catalogCurrency(UUID creator) {
        return jdbc.sql("SELECT currency FROM creator_membership_settings WHERE creator_id = :creator")
                .param("creator", creator).query(String.class).list();
    }

    Audience audience(UUID creator, Period range, Instant at, long active, long overlap) {
        return jdbc.sql("""
                SELECT count(*) AS followers, count(*) FILTER (WHERE created_at >= :lower AND created_at < :upper
                    AND created_at <= :at) AS new_follows
                FROM creator_follows WHERE creator_id = :creator
                """).param("creator", creator).param("lower", utc(range.start())).param("upper", utc(range.endExclusive()))
                .param("at", utc(at)).query((row, ignored) -> new Audience(row.getLong("followers"), row.getLong("new_follows"),
                        overlap, row.getLong("followers") + active - overlap)).single();
    }

    Content content(UUID creator, Period range, Instant at) {
        return jdbc.sql("""
                WITH owned AS MATERIALIZED (SELECT id, title, status FROM posts WHERE creator_id = :creator),
                reactions AS (
                    SELECT p.id, count(*) FILTER (WHERE l.created_at IS NOT NULL) AS likes,
                        count(*) FILTER (WHERE l.created_at IS NULL) AS undated_likes
                    FROM owned p JOIN post_likes l ON l.post_id = p.id
                    WHERE l.created_at IS NULL OR (l.created_at >= :lower AND l.created_at < :upper AND l.created_at <= :at)
                    GROUP BY p.id
                ), discussion AS (
                    SELECT p.id, count(*) FILTER (WHERE c.parent_id IS NULL) AS comments,
                        count(*) FILTER (WHERE c.parent_id IS NOT NULL) AS replies
                    FROM owned p JOIN comments c ON c.post_id = p.id LEFT JOIN comments parent ON parent.id = c.parent_id
                    WHERE c.status = 'VISIBLE' AND parent.hidden_at IS NULL
                        AND c.created_at >= :lower AND c.created_at < :upper AND c.created_at <= :at
                    GROUP BY p.id
                ), per_post AS MATERIALIZED (
                    SELECT p.*, coalesce(r.likes,0) AS likes, coalesce(r.undated_likes,0) AS undated_likes,
                        coalesce(d.comments,0) AS comments, coalesce(d.replies,0) AS replies,
                        coalesce(r.likes,0) + coalesce(d.comments,0) + coalesce(d.replies,0) AS engagement
                    FROM owned p LEFT JOIN reactions r ON r.id = p.id LEFT JOIN discussion d ON d.id = p.id
                ), totals AS (
                    SELECT count(*) FILTER (WHERE status='PUBLISHED') AS published,
                        count(*) FILTER (WHERE status='DRAFT') AS drafts, coalesce(sum(likes),0) AS total_likes,
                        coalesce(sum(undated_likes),0) AS total_undated_likes,
                        coalesce(sum(comments),0) AS total_comments, coalesce(sum(replies),0) AS total_replies
                    FROM per_post
                )
                SELECT totals.*, top.* FROM totals LEFT JOIN LATERAL (
                    SELECT * FROM per_post WHERE engagement > 0 OR undated_likes > 0
                    ORDER BY engagement DESC, id LIMIT 20
                ) top ON true ORDER BY top.engagement DESC NULLS LAST, top.id
                """).param("creator", creator).param("lower", utc(range.start())).param("upper", utc(range.endExclusive()))
                .param("at", utc(at)).query((result) -> {
                    result.next();
                    long published = result.getLong("published");
                    long drafts = result.getLong("drafts");
                    long likes = result.getLong("total_likes");
                    long undated = result.getLong("total_undated_likes");
                    long comments = result.getLong("total_comments");
                    long replies = result.getLong("total_replies");
                    List<TopPost> top = new ArrayList<>();
                    do {
                        UUID id = result.getObject("id", UUID.class);
                        if (id != null) {
                            top.add(new TopPost(id, result.getString("title"), result.getString("status"),
                                    result.getLong("likes"), result.getLong("undated_likes"), result.getLong("comments"),
                                    result.getLong("replies")));
                        }
                    } while (result.next());
                    return new Content(published, drafts, likes, undated, comments, replies, List.copyOf(top));
                });
    }

    record TierIdentity(UUID id, String name, String status) { }
}
