package com.creatorhub.moderation;

import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import com.creatorhub.creator.CreatorVisibility;
import com.creatorhub.moderation.ModerationApi.TargetType;
import com.creatorhub.post.PostEngagement;
import com.creatorhub.shared.exception.ApiProblem;
import com.creatorhub.user.ProfileAccess;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

@Component
class ModerationTargets {
    private final JdbcClient jdbc;
    private final PostEngagement posts;
    private final Clock clock;

    ModerationTargets(JdbcClient jdbc, PostEngagement posts, Clock clock) {
        this.jdbc = jdbc;
        this.posts = posts;
        this.clock = clock;
    }

    UUID userTarget(String username) {
        return jdbc.sql("select id from users where lower(username) = lower(cast(:username as text) collate pg_catalog.\"C\")")
                .param("username", username).query(UUID.class).optional().orElseThrow(ModerationTargets::unavailable);
    }

    UUID requireReportable(Jwt jwt, TargetType type, UUID targetId) {
        var now = clock.instant().atOffset(ZoneOffset.UTC);
        return switch (type) {
            case USER -> jdbc.sql("""
                    select u.id from users u join user_profiles p on p.user_id = u.id
                    where u.id = :id and %s and %s
                    """.formatted(ProfileAccess.ACTIVE_ACCOUNT, ProfileAccess.VISIBLE_PROFILE))
                    .param("id", targetId).param("registered", true).param("now", now)
                    .query(UUID.class).optional().orElseThrow(ModerationTargets::unavailable);
            case CREATOR -> jdbc.sql("""
                    select c.user_id from creator_profiles c join users u on u.id = c.user_id
                    where c.id = :id and
                    """ + CreatorVisibility.published("c", "u"))
                    .param("id", targetId).param("now", now)
                    .query(UUID.class).optional().orElseThrow(ModerationTargets::unavailable);
            case POST -> {
                requireReadablePost(jwt, targetId);
                yield jdbc.sql("""
                        select c.user_id from posts p join creator_profiles c on c.id = p.creator_id where p.id = :id
                        """).param("id", targetId).query(UUID.class).optional().orElseThrow(ModerationTargets::unavailable);
            }
            case COMMENT -> {
                var target = jdbc.sql("""
                        select c.post_id, c.author_id from comments c left join comments parent on parent.id = c.parent_id
                        where c.id = :id and c.status = 'VISIBLE' and c.platform_hidden_at is null
                            and parent.hidden_at is null and parent.platform_hidden_at is null
                        """).param("id", targetId).query((row, index) ->
                                new CommentTarget(row.getObject("post_id", UUID.class), row.getObject("author_id", UUID.class)))
                        .optional().orElseThrow(ModerationTargets::unavailable);
                requireReadablePost(jwt, target.postId());
                yield target.authorId();
            }
        };
    }

    void setHidden(TargetType type, UUID targetId, boolean hidden, Instant at) {
        String table = switch (type) {
            case CREATOR -> "creator_profiles";
            case POST -> "posts";
            case COMMENT -> "comments";
            case USER -> throw new ApiProblem(HttpStatus.CONFLICT, "moderation_action_unavailable",
                    "Use the existing account restrictions for user accounts.");
        };
        if (type == TargetType.COMMENT) {
            jdbc.sql("""
                    select p.id from posts p join comments c on c.post_id = p.id where c.id = :id for update of p
                    """).param("id", targetId).query(UUID.class).optional();
        }
        String state = hidden ? " is null" : " is not null";
        int updated = jdbc.sql("update " + table + " set platform_hidden_at = :at where id = :id and platform_hidden_at" + state)
                .param("id", targetId).param("at", hidden ? at.atOffset(ZoneOffset.UTC) : null, Types.TIMESTAMP_WITH_TIMEZONE)
                .update();
        if (updated != 1) {
            throw new ApiProblem(HttpStatus.CONFLICT, "moderation_action_unavailable",
                    "The resource is unavailable or its platform restriction has already changed.");
        }
    }

    private void requireReadablePost(Jwt jwt, UUID id) {
        var access = posts.engagementPosts(jwt, List.of(id)).get(id);
        if (access == null || !access.fullAccess()) throw unavailable();
    }

    private static ApiProblem unavailable() {
        return new ApiProblem(HttpStatus.NOT_FOUND, "report_target_unavailable", "This resource cannot be reported.");
    }

    private record CommentTarget(UUID postId, UUID authorId) {}
}
