package com.creatorhub.notification;

import com.creatorhub.billing.entitlement.PaidMembershipEntitlements;
import com.creatorhub.creator.CreatorVisibility;
import com.creatorhub.post.PostEngagement;
import com.creatorhub.post.PostEngagementAccess;
import com.creatorhub.shared.outbox.DomainOutbox.Kind;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.sql.Types;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.creatorhub.notification.NotificationModels.*;
import static com.creatorhub.notification.NotificationStore.uuid;

@Component
class NotificationRecipients {
    private static final String ACTIVE = "(u.status = 'ACTIVE' or (u.status = 'SUSPENDED' and u.suspended_until <= statement_timestamp()))";
    private static final String VISIBLE_COMMENT = """
            c.status = 'VISIBLE' and c.platform_hidden_at is null
            and parent.hidden_at is null and parent.platform_hidden_at is null
            """;
    private final JdbcClient jdbc;
    private final PostEngagement posts;
    private final PaidMembershipEntitlements entitlements;
    private final Clock clock;

    NotificationRecipients(JdbcClient jdbc, PostEngagement posts, PaidMembershipEntitlements entitlements, Clock clock) {
        this.jdbc = jdbc;
        this.posts = posts;
        this.entitlements = entitlements;
        this.clock = clock;
    }

    Optional<UUID> direct(Event event, Kind kind) {
        return switch (kind) {
            case FOLLOW_CREATED -> follow(event).map(Follow::recipient);
            case POST_LIKED -> postOwner(event.resource()).filter(owner -> readable(owner, event.resource()));
            case COMMENT_CREATED -> commentTarget(event, false, false);
            case COMMENT_REPLY_CREATED -> commentTarget(event, true, true);
            case COMMENT_LIKED -> commentTarget(event, true, false);
            case POST_PUBLISHED -> Optional.empty();
            default -> Optional.ofNullable(event.recipient());
        };
    }

    boolean eligible(UUID id, Kind kind) {
        String scope = kind == Kind.ACCOUNT_RESTRICTED ? "u.status in ('ACTIVE','SUSPENDED','BANNED')" : ACTIVE;
        return jdbc.sql("select exists(select 1 from users u where u.id = :id and " + scope + ")")
                .param("id", id).query(Boolean.class).single();
    }

    List<UUID> reportRecipients(Event event, int limit) {
        return jdbc.sql("""
                select distinct reporter_user_id from content_reports
                where case_id = :case and (cast(:after as uuid) is null or reporter_user_id > :after)
                order by reporter_user_id limit :limit
                """).param("case", event.resource()).param("after", event.cursor(), Types.OTHER).param("limit", limit)
                .query(UUID.class).list();
    }

    Optional<String> email(UUID id) {
        return jdbc.sql("select u.email from users u where u.id = :id and " + ACTIVE)
                .param("id", id).query(String.class).optional();
    }

    List<Candidate> publicationCandidates(Event event, int limit) {
        return jdbc.sql("""
                with source as (select creator_id from posts
                    where id = :post and status = 'PUBLISHED' and platform_hidden_at is null), candidates as (
                    select f.follower_user_id as id, true as follower
                    from source p join creator_follows f on f.creator_id = p.creator_id
                    where (cast(:after as uuid) is null or f.follower_user_id > :after)
                  union all
                    select c.subscriber_user_id, false
                    from source p join checkout_sessions c on c.creator_id = p.creator_id
                    where (cast(:after as uuid) is null or c.subscriber_user_id > :after)
                    and c.status = 'PAYMENT_CONFIRMED' and c.purchase_released_at is null
                )
                select id, bool_or(follower) as follower from candidates group by id order by id limit :limit
                """).param("post", event.resource()).param("after", event.cursor(), Types.OTHER).param("limit", limit)
                .query((row, index) -> new Candidate(uuid(row, "id"), row.getBoolean("follower"))).list();
    }

    boolean publicationEligible(Event event, Candidate candidate, UUID creator) {
        return post(candidate.recipient(), event.resource()).filter(PostEngagementAccess::fullAccess)
                .map(access -> !"PUBLIC".equals(access.audience()) || candidate.follower()
                        || !entitlements.qualifyingTiers(candidate.recipient(), List.of(creator), clock.instant())
                        .getOrDefault(creator, Set.of()).isEmpty()).orElse(false);
    }

    Optional<UUID> publicationCreator(UUID postId) {
        return jdbc.sql("select creator_id from posts where id = :id and status = 'PUBLISHED' and platform_hidden_at is null")
                .param("id", postId).query(UUID.class).optional();
    }

    List<Item> render(UUID recipient, List<Entry> rows) {
        List<UUID> postIds = rows.stream().map(entry -> postId(entry.event(), entry.event().kind()))
                .filter(id -> id != null).distinct().toList();
        Map<UUID, PostEngagementAccess> access = postIds.isEmpty() ? Map.of() : posts.notificationPosts(recipient, postIds);
        List<UUID> commentIds = rows.stream().filter(entry -> discussion(entry.event().kind()))
                .map(entry -> entry.event().resource()).distinct().toList();
        Set<UUID> visible = visibleComments(commentIds);
        return rows.stream().map(entry -> render(recipient, entry, access, visible)).toList();
    }

    private Item render(UUID recipient, Entry row, Map<UUID, PostEngagementAccess> access, Set<UUID> comments) {
        Event event = row.event();
        Kind kind = event.kind();
        UUID postId = postId(event, kind);
        boolean available = true;
        String target = fixedTarget(kind);
        if (kind == Kind.FOLLOW_CREATED) {
            var follow = follow(event).filter(value -> recipient.equals(value.recipient()));
            target = follow.filter(value -> slug(value.slug())).map(value -> "/c/" + value.slug()).orElse(null);
            available = follow.isPresent();
        } else if (postId != null) {
            var view = access.get(postId);
            available = view != null && view.fullAccess() && (!discussion(kind) || comments.contains(event.resource()));
            if (available && slug(view.creator().slug()) && slug(view.slug())) {
                target = "/c/" + view.creator().slug() + "/posts/" + view.slug() + (discussion(kind) ? "#post-discussion" : "");
            }
        }
        return new Item(row.id(), kind, category(kind), available ? message(kind) : "This activity is no longer available.",
                target, row.createdAt(), row.readAt());
    }

    private Set<UUID> visibleComments(Collection<UUID> ids) {
        if (ids.isEmpty()) return Set.of();
        return jdbc.sql("select c.id from comments c left join comments parent on parent.id = c.parent_id"
                        + " where c.id in (:ids) and " + VISIBLE_COMMENT)
                .param("ids", ids).query(UUID.class).set();
    }

    private Optional<UUID> commentTarget(Event event, boolean author, boolean parentAuthor) {
        if (event.related() == null) return Optional.empty();
        String recipient = parentAuthor ? "parent.author_id" : author ? "c.author_id" : "creator.user_id";
        return jdbc.sql("select " + recipient + " from comments c left join comments parent on parent.id = c.parent_id"
                        + " join posts post on post.id = c.post_id join creator_profiles creator on creator.id = post.creator_id"
                        + " where c.id = :comment and c.post_id = :post and " + VISIBLE_COMMENT
                        + (parentAuthor ? " and parent.status = 'VISIBLE'" : ""))
                .param("comment", event.resource()).param("post", event.related()).query(UUID.class).optional()
                .filter(owner -> readable(owner, event.related()));
    }

    private Optional<UUID> postOwner(UUID post) {
        return jdbc.sql("select c.user_id from posts p join creator_profiles c on c.id = p.creator_id where p.id = :post")
                .param("post", post).query(UUID.class).optional();
    }

    private Optional<Follow> follow(Event event) {
        if (event.actor() == null) return Optional.empty();
        return jdbc.sql("""
                select c.user_id,c.slug from creator_follows f join creator_profiles c on c.id = f.creator_id
                    join users u on u.id = c.user_id
                where f.creator_id = :creator and f.follower_user_id = :actor and
                """ + CreatorVisibility.published("c", "u")).param("creator", event.resource()).param("actor", event.actor())
                .param("now", clock.instant().atOffset(ZoneOffset.UTC)).query((row, index) ->
                        new Follow(uuid(row, "user_id"), row.getString("slug"))).optional();
    }

    private Optional<PostEngagementAccess> post(UUID recipient, UUID post) {
        return Optional.ofNullable(posts.notificationPosts(recipient, List.of(post)).get(post));
    }

    private boolean readable(UUID recipient, UUID post) {
        return post(recipient, post).filter(PostEngagementAccess::fullAccess).isPresent();
    }

    private static UUID postId(Event event, Kind kind) {
        return switch (kind) {
            case POST_LIKED, POST_PUBLISHED -> event.resource();
            case COMMENT_CREATED, COMMENT_REPLY_CREATED, COMMENT_LIKED -> event.related();
            default -> null;
        };
    }

    private static boolean discussion(Kind kind) {
        return kind == Kind.COMMENT_CREATED || kind == Kind.COMMENT_REPLY_CREATED || kind == Kind.COMMENT_LIKED;
    }

    private static boolean slug(String value) { return value != null && value.matches("[a-z0-9][a-z0-9-]{0,80}"); }

    private record Follow(UUID recipient, String slug) {}
}
