package com.creatorhub.creator;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.creatorhub.creator.CreatorInputs.Onboarding;
import com.creatorhub.creator.CreatorProfile.PublicationStatus;
import com.creatorhub.creator.CreatorResponses.Category;
import com.creatorhub.shared.profile.SocialLinks.Link;
import com.creatorhub.shared.profile.SocialLinks.Platform;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class CreatorStorage {

    static final String PROFILE_COLUMNS = """
            c.id, c.slug, c.display_name, c.tagline, c.about, c.avatar_media_id, c.cover_media_id, c.publication_status,
            c.published_at, c.created_at, c.updated_at
            """;

    private final JdbcClient jdbc;

    CreatorStorage(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<CreatorProfile> findOwner(UUID owner, Instant now) {
        return jdbc.sql("select " + PROFILE_COLUMNS + """
                from creator_profiles c join users u on u.id = c.user_id
                where c.user_id = :owner and
                """ + CreatorVisibility.activeAccount("u"))
                .param("owner", owner).param("now", utc(now)).query((row, index) -> profile(row)).optional();
    }

    boolean exists(UUID owner) {
        return jdbc.sql("select exists(select 1 from creator_profiles where user_id = ?)")
                .param(owner).query(Boolean.class).single();
    }

    void create(UUID id, UUID owner, Onboarding request, Instant now) {
        jdbc.sql("""
                insert into creator_profiles
                    (id, user_id, slug, display_name, tagline, about, publication_status, onboarding_rules_version,
                     onboarding_accepted_at, created_at, updated_at)
                values (:id, :owner, :slug, :name, :tagline, :about, 'DRAFT', :rules, :now, :now, :now)
                """).param("id", id).param("owner", owner).param("slug", request.slug()).param("name", request.displayName())
                .param("tagline", request.tagline()).param("about", request.about(), Types.VARCHAR)
                .param("rules", CreatorInputs.RULES_VERSION).param("now", utc(now)).update();
    }

    void edit(CreatorProfile profile) {
        jdbc.sql("""
                update creator_profiles set slug = :slug, display_name = :name, tagline = :tagline,
                    about = :about, updated_at = :now where id = :id
                """).param("id", profile.id()).param("slug", profile.slug()).param("name", profile.displayName())
                .param("tagline", profile.tagline(), Types.VARCHAR).param("about", profile.about(), Types.VARCHAR)
                .param("now", utc(profile.updatedAt())).update();
    }

    void publish(UUID id, Instant now) {
        jdbc.sql("update creator_profiles set publication_status = 'PUBLISHED', published_at = :now, updated_at = :now where id = :id")
                .param("id", id).param("now", utc(now)).update();
    }

    void unpublish(UUID id, Instant now) {
        jdbc.sql("update creator_profiles set publication_status = 'UNPUBLISHED', updated_at = :now where id = :id")
                .param("id", id).param("now", utc(now)).update();
    }

    List<Category> activeCategories() {
        return jdbc.sql("""
                select id, slug, name, description from creator_categories where active order by sort_order, slug
                """).query((row, index) -> category(row)).list();
    }

    List<Category> requestedCategories(List<String> slugs) {
        List<Category> categories = jdbc.sql("""
                select id, slug, name, description from creator_categories
                where active and slug in (:slugs) order by sort_order, slug
                """).param("slugs", slugs).query((row, index) -> category(row)).list();
        if (categories.size() != slugs.size()) {
            throw CreatorProblems.invalid("Choose only active categories.");
        }
        return categories;
    }

    Map<UUID, List<Category>> categoriesFor(List<UUID> creators) {
        Map<UUID, List<Category>> categories = new HashMap<>();
        if (!creators.isEmpty()) {
            jdbc.sql("""
                    select a.creator_id, d.id, d.slug, d.name, d.description
                    from creator_category_assignments a join creator_categories d on d.id = a.category_id
                    where a.creator_id in (:ids) and d.active order by d.sort_order, d.slug
                    """).param("ids", creators).query((row, index) -> Map.entry(row.getObject("creator_id", UUID.class), category(row)))
                    .list().forEach(entry -> categories.computeIfAbsent(entry.getKey(), id -> new ArrayList<>()).add(entry.getValue()));
        }
        return categories;
    }

    List<Category> categoriesFor(UUID id) {
        return categoriesFor(List.of(id)).getOrDefault(id, List.of());
    }

    void replaceCategories(UUID id, List<Category> categories) {
        jdbc.sql("delete from creator_category_assignments where creator_id = ?").param(id).update();
        for (Category category : categories) {
            jdbc.sql("insert into creator_category_assignments (creator_id, category_id) values (?, ?)")
                    .params(id, category.id()).update();
        }
    }

    List<Link> links(UUID id) {
        return jdbc.sql("""
                select platform, url from creator_social_links where creator_id = ? order by sort_order
                """).param(id).query((row, index) -> new Link(Platform.valueOf(row.getString("platform")), row.getString("url"))).list();
    }

    void replaceLinks(UUID id, List<Link> links, Instant now) {
        jdbc.sql("delete from creator_social_links where creator_id = ?").param(id).update();
        for (int position = 0; position < links.size(); position++) {
            Link link = links.get(position);
            jdbc.sql("""
                    insert into creator_social_links (creator_id, platform, url, sort_order, created_at, updated_at)
                    values (:id, :platform, :url, :position, :now, :now)
                    """).param("id", id).param("platform", link.platform().name()).param("url", link.url())
                    .param("position", position).param("now", utc(now)).update();
        }
    }

    static CreatorProfile profile(ResultSet row) throws SQLException {
        return new CreatorProfile(row.getObject("id", UUID.class), row.getString("slug"), row.getString("display_name"),
                row.getString("tagline"), row.getString("about"), row.getObject("avatar_media_id", UUID.class),
                row.getObject("cover_media_id", UUID.class), PublicationStatus.valueOf(row.getString("publication_status")),
                timestamp(row, "published_at"), timestamp(row, "created_at"), timestamp(row, "updated_at"));
    }

    static OffsetDateTime utc(Instant time) {
        return time.atOffset(ZoneOffset.UTC);
    }

    private static Category category(ResultSet row) throws SQLException {
        return new Category(row.getObject("id", UUID.class), row.getString("slug"), row.getString("name"), row.getString("description"));
    }

    private static Instant timestamp(ResultSet row, String name) throws SQLException {
        OffsetDateTime instant = row.getObject(name, OffsetDateTime.class);
        return instant == null ? null : instant.toInstant();
    }
}
