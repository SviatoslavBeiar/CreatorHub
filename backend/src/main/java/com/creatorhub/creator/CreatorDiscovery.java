package com.creatorhub.creator;

import java.sql.Types;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.creatorhub.creator.CreatorResponses.Category;
import com.creatorhub.creator.CreatorResponses.CreatorSummary;
import com.creatorhub.creator.CreatorResponses.Page;
import com.creatorhub.creator.CreatorResponses.PublicCreator;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class CreatorDiscovery {

    private static final String PUBLISHED = """
            from creator_profiles c join users u on u.id = c.user_id
            where %s
            """.formatted(CreatorVisibility.published("c", "u"));
    private static final String ACTIVE_FOLLOWERS = """
            from creator_follows f join users follower on follower.id = f.follower_user_id
            where %s
            """.formatted(CreatorVisibility.activeAccount("follower"));
    private static final String COUNT_COLUMN = "(select count(*) " + ACTIVE_FOLLOWERS + " and f.creator_id = c.id) as follower_count";

    private final JdbcClient jdbc;
    private final CreatorStorage storage;

    CreatorDiscovery(JdbcClient jdbc, CreatorStorage storage) {
        this.jdbc = jdbc;
        this.storage = storage;
    }

    Optional<UUID> publishedId(String slug, Instant now) {
        return jdbc.sql("select c.id " + PUBLISHED + " and lower(c.slug) = :slug")
                .param("slug", slug).param("now", CreatorStorage.utc(now)).query(UUID.class).optional();
    }

    Optional<PublicCreator> publicPage(String slug, UUID viewer, Instant now) {
        return jdbc.sql("select " + CreatorStorage.PROFILE_COLUMNS + "," + COUNT_COLUMN + "," + """
                exists(select 1 from creator_follows own where own.creator_id = c.id and own.follower_user_id = :viewer)
                as following
                """ + PUBLISHED + " and lower(c.slug) = :slug")
                .param("viewer", viewer, Types.OTHER).param("slug", slug).param("now", CreatorStorage.utc(now))
                .query((row, index) -> new ViewedCreator(CreatorStorage.profile(row), row.getLong("follower_count"),
                        row.getBoolean("following")))
                .optional()
                .map(found -> {
                    UUID id = found.profile().id();
                    return PublicCreator.from(found.profile(), storage.categoriesFor(id), found.followers(),
                            storage.links(id), found.following());
                });
    }

    Page list(String query, String category, String sort, UUID follower, int page, int size, Instant now) {
        var source = new StringBuilder(PUBLISHED);
        Map<String, Object> parameters = new HashMap<>();
        parameters.put("now", CreatorStorage.utc(now));
        if (query != null) {
            source.append("""
                    and (strpos(lower(c.slug), lower(cast(:query as text) collate pg_catalog."C")) > 0
                         or strpos(lower(c.display_name collate pg_catalog.pg_unicode_fast),
                                   lower(cast(:query as text) collate pg_catalog.pg_unicode_fast)) > 0
                         or strpos(lower(c.tagline collate pg_catalog.pg_unicode_fast),
                                   lower(cast(:query as text) collate pg_catalog.pg_unicode_fast)) > 0)
                    """);
            parameters.put("query", query);
        }
        if (category != null) {
            source.append("""
                    and exists (select 1 from creator_category_assignments ca join creator_categories category
                                on category.id = ca.category_id
                                where ca.creator_id = c.id and category.slug = :category and category.active)
                    """);
            parameters.put("category", category);
        }
        if (follower != null) {
            source.append("""
                    and exists (select 1 from creator_follows own where own.creator_id = c.id and own.follower_user_id = :follower)
                    """);
            parameters.put("follower", follower);
        }
        String order = switch (sort) {
            case "recent" -> "c.published_at desc, ";
            case "name" -> "lower(c.display_name collate pg_catalog.pg_unicode_fast), ";
            case "followers" -> "follower_count desc, ";
            default -> throw CreatorProblems.invalid("Choose a supported creator sort order.");
        };
        long total = jdbc.sql("select count(*) " + source).params(parameters).query(Long.class).single();
        List<View> results = jdbc.sql("select " + CreatorStorage.PROFILE_COLUMNS + "," + COUNT_COLUMN + " "
                        + source + " order by " + order + "c.slug, c.id limit :size offset :offset")
                .params(parameters).param("size", size).param("offset", (long) page * size)
                .query((row, index) -> new View(CreatorStorage.profile(row), row.getLong("follower_count"))).list();
        Map<UUID, List<Category>> categories = storage.categoriesFor(results.stream().map(result -> result.profile().id()).toList());
        List<CreatorSummary> items = results.stream().map(result -> CreatorSummary.from(result.profile(),
                categories.getOrDefault(result.profile().id(), List.of()), result.followers())).toList();
        return new Page(items, page, size, total);
    }

    long followerCount(UUID creator, Instant now) {
        return jdbc.sql("select count(*) " + ACTIVE_FOLLOWERS + " and f.creator_id = :id")
                .param("id", creator).param("now", CreatorStorage.utc(now)).query(Long.class).single();
    }

    Optional<UUID> follow(String slug, UUID viewer, Instant now) {
        var result = jdbc.sql("""
                with target as (
                    select c.id, c.user_id
                """ + PUBLISHED + """
                    and lower(c.slug) = :slug
                ), added as (
                    insert into creator_follows(follower_user_id, creator_id, created_at)
                    select :viewer, id, :now from target where user_id <> :viewer on conflict do nothing returning creator_id
                )
                select case when not exists (select 1 from target) then 'UNAVAILABLE'
                            when exists (select 1 from target where user_id = :viewer) then 'SELF'
                            else 'OK' end as status, (select creator_id from added) as creator_id
                """).param("viewer", viewer).param("slug", slug).param("now", CreatorStorage.utc(now))
                .query((row, index) -> new FollowResult(row.getString("status"), row.getObject("creator_id", UUID.class))).single();
        if ("UNAVAILABLE".equals(result.status())) {
            throw CreatorProblems.unavailable();
        }
        if ("SELF".equals(result.status())) {
            throw CreatorProblems.conflict("creator_self_follow", "You cannot follow your own creator page.");
        }
        return Optional.ofNullable(result.added());
    }

    void unfollow(String slug, UUID viewer) {
        jdbc.sql("""
                delete from creator_follows where follower_user_id = :viewer
                and creator_id = (select id from creator_profiles where lower(slug) = :slug)
                """).param("viewer", viewer).param("slug", slug).update();
    }

    private record View(CreatorProfile profile, long followers) {}

    private record FollowResult(String status, UUID added) {}

    private record ViewedCreator(CreatorProfile profile, long followers, boolean following) {}
}
