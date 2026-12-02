package com.creatorhub.user;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.creatorhub.user.ProfileResponses.Platform;
import com.creatorhub.user.ProfileResponses.PublicProfile;
import com.creatorhub.user.ProfileResponses.SearchItem;
import com.creatorhub.user.ProfileResponses.SearchPage;
import com.creatorhub.user.ProfileResponses.SocialLink;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class ProfileDirectory {
    private static final String VISIBLE_USERS = """
            from users u join user_profiles p on p.user_id = u.id
            where %s and %s
            """.formatted(ProfileAccess.ACTIVE_ACCOUNT, ProfileAccess.VISIBLE_PROFILE);

    private static final String SEARCH = VISIBLE_USERS + """
            and (strpos(lower(u.username), lower(cast(:query as text) collate pg_catalog."C")) > 0
                 or strpos(lower(p.display_name collate pg_catalog.pg_unicode_fast),
                           lower(cast(:query as text) collate pg_catalog.pg_unicode_fast)) > 0)
            """;

    private final JdbcClient jdbc;

    ProfileDirectory(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<PublicProfile> find(String username, boolean registered, Instant now) {
        return jdbc.sql("""
                select u.id, u.username, p.display_name, p.bio, p.location, p.avatar_id, p.cover_id
                """ + VISIBLE_USERS + """
                and lower(u.username) = lower(cast(:username as text) collate pg_catalog."C")
                """).param("registered", registered).param("now", now.atOffset(ZoneOffset.UTC)).param("username", username)
                .query((row, index) -> new PublicProfile(row.getString("username"), row.getString("display_name"),
                        row.getString("bio"), row.getString("location"), mediaUrl(row, "avatar_id"),
                        mediaUrl(row, "cover_id"), links(row.getObject("id", UUID.class))))
                .optional();
    }

    SearchPage search(String query, int page, int size, boolean registered, Instant now) {
        Map<String, Object> parameters = Map.of("query", query, "registered", registered, "now", now.atOffset(ZoneOffset.UTC));
        long total = jdbc.sql("select count(*) " + SEARCH).params(parameters).query(Long.class).single();
        List<SearchItem> items = jdbc.sql("""
                select u.username, p.display_name, left(p.bio, 160) as bio, p.avatar_id
                """ + SEARCH + " order by lower(u.username), u.id limit :size offset :offset")
                .params(parameters).param("size", size).param("offset", (long) page * size)
                .query((row, index) -> new SearchItem(row.getString("username"), row.getString("display_name"),
                        row.getString("bio"), mediaUrl(row, "avatar_id"))).list();
        return new SearchPage(items, page, size, total);
    }

    List<SocialLink> links(UUID owner) {
        return jdbc.sql("""
                select platform, url from user_social_links where user_id = :user order by sort_order
                """).param("user", owner).query((row, index) ->
                new SocialLink(Platform.valueOf(row.getString("platform")), row.getString("url"))).list();
    }

    void replaceLinks(UUID owner, List<SocialLink> links) {
        jdbc.sql("delete from user_social_links where user_id = :user").param("user", owner).update();
        for (int position = 0; position < links.size(); position++) {
            SocialLink link = links.get(position);
            jdbc.sql("""
                    insert into user_social_links (user_id, platform, url, sort_order)
                    values (:user, :platform, :url, :position)
                    """).param("user", owner).param("platform", link.platform().name())
                    .param("url", link.url()).param("position", position).update();
        }
    }

    private static String mediaUrl(ResultSet row, String column) throws SQLException {
        return ProfileAccess.mediaUrl(row.getObject(column, UUID.class));
    }
}
