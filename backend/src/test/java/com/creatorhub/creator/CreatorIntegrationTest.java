package com.creatorhub.creator;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.creatorhub.auth.security.AccessTokens;
import com.creatorhub.user.GlobalRole;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.HttpHeaders.SET_COOKIE;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Testcontainers
class CreatorIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-bookworm");
    private static final String API = "/api/v1/creators";
    private static final String FOLLOWING = "/api/v1/users/me/following";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient jdbc;
    @Autowired AccessTokens access;

    @BeforeEach
    void resetFixtures() {
        jdbc.sql("truncate users cascade").update();
        jdbc.sql("update creator_categories set active = true").update();
    }

    @Test
    void onboardingCreatesOneDraftAndEnablesLiveCreatorAuthorityWithoutReplacingSession() throws Exception {
        Account staff = account("operator", "ACTIVE", "ADMIN", "MODERATOR");
        authenticated(get(API + "/me"), staff).andExpect(status().isForbidden());
        authenticated(get(API + "/me/onboarding-status"), staff).andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("ELIGIBLE"))
                .andExpect(jsonPath("$.rulesVersion").value("creator-guidelines-v1"));
        onboard(staff, details("  Operator-Art  ", "The Studio", null, "writing"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.publicationStatus").value("DRAFT"))
                .andExpect(jsonPath("$.slug").value("operator-art")).andExpect(jsonPath("$.missingFields[0]").value("about"));
        authenticated(get(API + "/me"), staff).andExpect(status().isOk());
        authenticated(get("/api/v1/auth/me"), staff).andExpect(status().isOk())
                .andExpect(jsonPath("$.roles", containsInAnyOrder("USER", "CREATOR", "ADMIN", "MODERATOR")));
        authenticated(get("/api/v1/auth/sessions"), staff).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].current").value(true));
        authenticated(get(API + "/me/onboarding-status"), staff).andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("COMPLETED"));
        mvc.perform(get(API + "/operator-art")).andExpect(status().isNotFound());
        onboard(staff, details("another-studio", "Another Studio", null, "writing")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("creator_exists"));
        assertThat(jdbc.sql("""
                select count(*) from audit_logs where actor_user_id = :user and target_id = :user
                and action = 'CREATOR_ONBOARDED' and metadata ->> 'rulesVersion' = 'creator-guidelines-v1'
                """).param("user", staff.id()).query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("""
                select count(*) from creator_profiles where user_id = ? and onboarding_accepted_at is not null
                and onboarding_rules_version = 'creator-guidelines-v1'
                """).param(staff.id()).query(Long.class).single()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING_VERIFICATION", "SUSPENDED", "BANNED", "DEACTIVATED"})
    void blockedAccountsCannotOnboard(String state) throws Exception {
        Account account = account("ineligible", state);
        onboard(account, details("unavailable", "Unavailable", null, "other")).andExpect(status().isUnauthorized());
        authenticated(get(API + "/me/onboarding-status"), account).andExpect(status().isUnauthorized());
        assertThat(totalProfiles()).isZero();
    }

    @Test
    void validatesOnboardingFieldsCategoryAvailabilityAndCsrf() throws Exception {
        Account user = account("normal", "ACTIVE");
        var good = details("valid-creator", "Valid Creator", null, "technology");
        authenticated(post(API + "/onboarding").contentType(APPLICATION_JSON).content(json.writeValueAsString(good)), user)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("csrf_invalid"));
        write(post(API + "/onboarding"), null, json.writeValueAsString(good)).andExpect(status().isUnauthorized());

        var invalid = new ArrayList<Map<String, Object>>();
        for (String slug : List.of("admin", "me", "bad--slug", "-starting", "weîrd", "a", "a".repeat(51))) {
            invalid.add(details(slug, "Valid Creator", null, "technology"));
        }
        invalid.add(details("valid-creator", "Valid Creator", null, "not-a-category"));
        invalid.add(details("valid-creator", "Valid Creator", null, "technology", "TECHNOLOGY"));
        invalid.add(details("valid-creator", "Valid Creator", null, "technology", "education", "music", "science"));
        invalid.add(details("valid-creator", "Valid Creator", null));
        for (var entry : Map.of("acceptRules", false, "rulesVersion", "old-rules", "roles", List.of("ADMIN")).entrySet()) {
            var input = new LinkedHashMap<>(good);
            input.put(entry.getKey(), entry.getValue());
            invalid.add(input);
        }
        for (Map<String, Object> input : invalid) {
            onboard(user, input).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("validation_failed"));
        }
        jdbc.sql("update creator_categories set active = false where slug = 'technology'").update();
        onboard(user, good).andExpect(status().isBadRequest());
        assertThat(totalProfiles()).isZero();
        mvc.perform(get(API + "/categories")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(13)).andExpect(jsonPath("$[0].slug").value("education"));
    }

    @Test
    void competingOnboardsAndSlugEditsRespectAccountAndCaseInsensitiveUniqueness() throws Exception {
        Account first = account("first", "ACTIVE");
        Account second = account("second", "ACTIVE");
        assertThat(race(
                () -> onboard(first, details("match-one", "First", null, "other")),
                () -> onboard(first, details("match-two", "First", null, "other"))))
                .containsExactlyInAnyOrder(201, 409);

        onboard(second, details("separate-slug", "Second", null, "music")).andExpect(status().isCreated());
        assertThat(race(
                () -> edit(first, "{\"slug\":\"Shared-Studio\"}"),
                () -> edit(second, "{\"slug\":\"SHARED-STUDIO\"}"))).containsExactlyInAnyOrder(200, 409);
        Account third = account("third", "ACTIVE");
        onboard(third, details("sHaReD-StUdIo", "Third", null, "writing")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("creator_slug_unavailable"));
        assertThat(totalProfiles()).isEqualTo(2);
        authenticated(get("/api/v1/auth/me"), third).andExpect(jsonPath("$.roles", containsInAnyOrder("USER")));
    }

    @Test
    void auditFailureRollsBackCreatorProfileCategoriesAndRole() throws Exception {
        Account user = account("rollback", "ACTIVE");
        // Applies only to the isolated Testcontainers database.
        jdbc.sql("alter table audit_logs add constraint ck_reject_test_creator check (target_id <> '" + user.id() + "'::uuid)")
                .update();
        try {
            onboard(user, details("fails-rollback", "Rollback", null, "technology"))
                    .andExpect(status().isInternalServerError()).andExpect(jsonPath("$.code").value("internal_error"));
            assertThat(totalProfiles()).isZero();
            assertThat(jdbc.sql("select count(*) from creator_category_assignments").query(Long.class).single()).isZero();
            authenticated(get("/api/v1/auth/me"), user).andExpect(jsonPath("$.roles", containsInAnyOrder("USER")));
        } finally {
            jdbc.sql("alter table audit_logs drop constraint ck_reject_test_creator").update();
        }
    }

    @Test
    void ownerEditsPublishesUnpublishesAndRepublishesWithStableSlug() throws Exception {
        Account creator = account("lifecycle", "ACTIVE");
        onboard(creator, details("initial-preview", "Preview", null, "other")).andExpect(status().isCreated());
        write(post(API + "/me/publish"), creator, null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("creator_not_ready"));
        authenticated(get(API + "/me/overview"), creator).andExpect(status().isOk())
                .andExpect(jsonPath("$.missingFields[0]").value("about")).andExpect(jsonPath("$.followerCount").value(0));
        Account outsider = account("outsider", "ACTIVE");
        write(post(API + "/me/publish"), outsider, null).andExpect(status().isForbidden());
        for (String patch : List.of("{\"userId\":\"" + outsider.id() + "\"}",
                "{\"publishedAt\":\"2026-01-01T00:00:00Z\"}", "{\"slug\":\"first\",\"slug\":\"second\"}",
                "{\"displayName\":null}", "{\"about\":7}", "{\"categorySlugs\":[]}",
                "{\"socialLinks\":[{\"platform\":\"WEBSITE\",\"url\":\"javascript:alert(1)\"}]}",
                "{\"socialLinks\":[{\"platform\":\"WEBSITE\",\"url\":\"https://user:pass@example.test\"}]}",
                "{\"socialLinks\":[{\"platform\":\"WEBSITE\",\"url\":\"https://site.test\"},{\"platform\":\"OTHER\",\"url\":\"HTTPS://SITE.test\"}]}")) {
            edit(creator, patch).andExpect(status().isBadRequest());
        }
        edit(creator, """
                {"slug":"The-Public-Studio","about":"A <b>literal</b> creator biography","categorySlugs":["music","technology"],
                 "socialLinks":[{"platform":"WEBSITE","url":"HTTPS://portfolio.example.test/works"},
                                {"platform":"GITHUB","url":"https://github.com/example"}]}
                """).andExpect(status().isOk()).andExpect(jsonPath("$.categories[0].slug").value("technology"))
                .andExpect(jsonPath("$.socialLinks[0].url").value("https://portfolio.example.test/works"));
        String firstPublished = response(write(post(API + "/me/publish"), creator, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.publicationStatus").value("PUBLISHED"))).path("publishedAt").asString();
        mvc.perform(get(API + "/THE-PUBLIC-STUDIO")).andExpect(status().isOk())
                .andExpect(jsonPath("$.about").value("A <b>literal</b> creator biography"))
                .andExpect(jsonPath("$.socialLinks[1].platform").value("GITHUB"))
                .andExpect(jsonPath("$.email").doesNotExist()).andExpect(jsonPath("$.userId").doesNotExist())
                .andExpect(jsonPath("$.roles").doesNotExist()).andExpect(jsonPath("$.updatedAt").doesNotExist());
        edit(creator, "{\"about\":null}").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("creator_not_ready"));
        write(post(API + "/me/unpublish"), creator, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.publishedAt").value(firstPublished))
                .andExpect(jsonPath("$.publicationStatus").value("UNPUBLISHED"));
        mvc.perform(get(API + "/the-public-studio")).andExpect(status().isNotFound());
        edit(creator, "{\"slug\":\"another-slug\"}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("creator_slug_locked"));
        edit(creator, "{\"socialLinks\":[]}").andExpect(status().isOk()).andExpect(jsonPath("$.socialLinks").isEmpty());
        String republished = response(write(post(API + "/me/publish"), creator, null).andExpect(status().isOk()))
                .path("publishedAt").asString();
        assertThat(Instant.parse(republished)).isAfter(Instant.parse(firstPublished));
    }

    @Test
    void concurrentPublicationAndClearingRequiredTextCannotPublishAnIncompletePage() throws Exception {
        Account creator = account("racing_owner", "ACTIVE");
        onboard(creator, details("racing-creator", "Ready Creator", "An initial complete profile", "other"))
                .andExpect(status().isCreated());

        assertThat(race(() -> write(post(API + "/me/publish"), creator, null),
                () -> edit(creator, "{\"about\":null}"))).containsExactlyInAnyOrder(200, 409);

        assertThat(jdbc.sql("""
                select (publication_status = 'PUBLISHED' and about is not null)
                    or (publication_status = 'DRAFT' and about is null)
                from creator_profiles where user_id = ?
                """).param(creator.id()).query(Boolean.class).single()).isTrue();
    }

    @Test
    void discoveryAndFollowingRespectEffectiveStatusCountsAndPrivatePersonalProfiles() throws Exception {
        Account alice = published("alice", "First Studio", "technology");
        published("charlie", "Third Studio", "technology");
        Account bob = published("bob", "Second Studio", "education");
        Account fan = account("follower", "ACTIVE");
        Account draft = account("draft", "ACTIVE");
        onboard(draft, details("hidden-studio", "Fourth Studio", "Draft only", "technology")).andExpect(status().isCreated());
        write(put(API + "/hidden-studio/follow"), fan, null).andExpect(status().isNotFound());
        write(put(API + "/alice/follow"), alice, null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("creator_self_follow"));
        assertThat(race(() -> write(put(API + "/ALICE/follow"), fan, null),
                () -> write(put(API + "/alice/follow"), fan, null))).containsExactly(204, 204);
        write(put(API + "/alice/follow"), bob, null).andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/users/alice")).andExpect(status().isNotFound());
        mvc.perform(get(API + "/alice")).andExpect(status().isOk()).andExpect(jsonPath("$.following").value(false))
                .andExpect(jsonPath("$.followerCount").value(2)).andExpect(jsonPath("$.about").value("Independent creator biography"))
                .andExpect(jsonPath("$.email").doesNotExist());
        authenticated(get(API + "/alice"), fan).andExpect(jsonPath("$.following").value(true));
        mvc.perform(get(API).param("q", "STUDIO").param("category", "TECHNOLOGY").param("sort", "name").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].slug").value("alice"));
        mvc.perform(get(API).param("category", "technology").param("sort", "name").param("size", "1").param("page", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].slug").value("charlie"));
        mvc.perform(get(API).param("sort", "followers")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].slug").value("alice")).andExpect(jsonPath("$.items[0].about").doesNotExist());
        mvc.perform(get(API).param("sort", "unrecognized")).andExpect(status().isBadRequest());
        mvc.perform(get(API).param("q", "x")).andExpect(status().isBadRequest());
        mvc.perform(get(API).param("size", "51")).andExpect(status().isBadRequest());
        authenticated(get(FOLLOWING), fan).andExpect(jsonPath("$.total").value(1));

        jdbc.sql("update users set status = 'SUSPENDED', suspended_until = now() + interval '1 day' where id = ?")
                .param(bob.id()).update();
        mvc.perform(get(API + "/alice")).andExpect(jsonPath("$.followerCount").value(1));
        authenticated(get(API + "/me"), bob).andExpect(status().isUnauthorized());
        mvc.perform(get(API + "/bob")).andExpect(status().isNotFound());
        jdbc.sql("update users set suspended_until = now() - interval '1 second' where id = ?").param(bob.id()).update();
        mvc.perform(get(API + "/bob")).andExpect(status().isOk());
        mvc.perform(get(API + "/alice")).andExpect(jsonPath("$.followerCount").value(2));

        write(post(API + "/me/unpublish"), alice, null).andExpect(status().isOk());
        authenticated(get(FOLLOWING), fan).andExpect(jsonPath("$.total").value(0));
        write(delete(API + "/alice/follow"), fan, null).andExpect(status().isNoContent());
        write(delete(API + "/alice/follow"), fan, null).andExpect(status().isNoContent());
        write(post(API + "/me/publish"), alice, null).andExpect(jsonPath("$.followerCount").value(1));
        authenticated(get(FOLLOWING), fan).andExpect(jsonPath("$.total").value(0));
        authenticated(get(FOLLOWING), bob).andExpect(jsonPath("$.total").value(1));
    }

    @Test
    void followerRankingKeepsEligibleCountsAndStableFilteredPages() throws Exception {
        published("ava", "Ranking Studio A", "technology");
        published("bea", "Ranking Studio B", "technology");
        Account zeroFollowers = published("cya", "Ranking Studio C", "technology");
        published("outside", "Ranking Studio D", "education");
        Account expired = account("expired", "ACTIVE");
        Account suspended = account("suspended", "ACTIVE");
        Account banned = account("banned", "BANNED");
        jdbc.sql("""
                update users set status = 'SUSPENDED', suspended_until = now() + case
                    when id = :expired then interval '-1 day' else interval '1 day' end
                where id in (:expired, :suspended)
                """).param("expired", expired.id()).param("suspended", suspended.id()).update();
        jdbc.sql("""
                insert into creator_follows (creator_id, follower_user_id)
                select c.id, f.follower_id from creator_profiles c join (values
                    ('ava', :expired), ('ava', :suspended), ('ava', :banned), ('bea', :active)
                ) f(slug, follower_id) on f.slug = c.slug
                """).param("expired", expired.id()).param("suspended", suspended.id())
                .param("banned", banned.id()).param("active", zeroFollowers.id()).update();

        mvc.perform(get(API).param("sort", "followers").param("q", "ranking studio")
                        .param("category", "technology").param("size", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.items[0].slug").value("ava")).andExpect(jsonPath("$.items[0].followerCount").value(1))
                .andExpect(jsonPath("$.items[1].slug").value("bea")).andExpect(jsonPath("$.items[1].followerCount").value(1));
        mvc.perform(get(API).param("sort", "followers").param("q", "ranking studio")
                        .param("category", "technology").param("size", "2").param("page", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].slug").value("cya")).andExpect(jsonPath("$.items[0].followerCount").value(0));
    }

    private Account published(String slug, String name, String category) throws Exception {
        Account account = account(slug, "ACTIVE");
        onboard(account, details(slug, name, "Independent creator biography", category)).andExpect(status().isCreated());
        write(post(API + "/me/publish"), account, null).andExpect(status().isOk());
        return account;
    }

    private ResultActions onboard(Account account, Map<String, Object> input) throws Exception {
        return write(post(API + "/onboarding"), account, json.writeValueAsString(input));
    }

    private ResultActions edit(Account account, String input) throws Exception {
        return write(patch(API + "/me"), account, input);
    }

    private ResultActions write(MockHttpServletRequestBuilder request, Account account, String input) throws Exception {
        var csrf = mvc.perform(get("/api/v1/auth/csrf")).andExpect(status().isOk()).andReturn().getResponse();
        String name = "CH-API-XSRF";
        String value = csrf.getHeader(SET_COOKIE).split(";", 2)[0].substring(name.length() + 1);
        request.cookie(new Cookie(name, value))
                .header("X-XSRF-TOKEN", json.readTree(csrf.getContentAsByteArray()).path("token").asString());
        if (input != null) {
            request.contentType(APPLICATION_JSON).content(input);
        }
        return authenticated(request, account);
    }

    private ResultActions authenticated(MockHttpServletRequestBuilder request, Account account) throws Exception {
        if (account != null) {
            request.header(AUTHORIZATION, "Bearer " + account.bearer());
        }
        return mvc.perform(request);
    }

    private JsonNode response(ResultActions request) {
        return json.readTree(request.andReturn().getResponse().getContentAsByteArray());
    }

    private Account account(String username, String state, String... extraRoles) {
        UUID user = UUID.randomUUID();
        UUID session = UUID.randomUUID();
        Instant now = Instant.now();
        jdbc.sql("insert into users(id, email, username, password_hash, status) values(?, ?, ?, ?, ?)")
                .params(user, username + "@example.test", username, "{argon2}integrationFixtureOnly", state).update();
        jdbc.sql("insert into user_profiles(user_id, display_name, visibility, bio) values(?, ?, 'PRIVATE', ?)")
                .params(user, "Private personal name", "Hidden personal biography").update();
        var roles = new ArrayList<>(List.of(extraRoles));
        roles.add("USER");
        for (String role : roles) {
            jdbc.sql("insert into user_roles(user_id, role_id) select ?, id from roles where name = ?")
                    .params(user, role).update();
        }
        jdbc.sql("""
                insert into auth_sessions(id, user_id, family_id, created_at, expires_at, last_activity_at)
                values (:id, :user, :id, :now, :expires, :now)
                """).param("id", session).param("user", user).param("now", now.atOffset(ZoneOffset.UTC))
                .param("expires", now.plusSeconds(3600).atOffset(ZoneOffset.UTC)).update();
        return new Account(user, access.issue(user, session, Set.of(GlobalRole.USER), now));
    }

    private long totalProfiles() {
        return jdbc.sql("select count(*) from creator_profiles").query(Long.class).single();
    }

    private Map<String, Object> details(String slug, String displayName, String about, String... categories) {
        Map<String, Object> payload = new LinkedHashMap<>(Map.of("slug", slug, "displayName", displayName,
                "tagline", "Creator work and community", "categorySlugs", List.of(categories), "acceptRules", true,
                "rulesVersion", "creator-guidelines-v1"));
        payload.put("about", about);
        return payload;
    }

    private List<Integer> race(Action first, Action second) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            List<Future<Integer>> results = new ArrayList<>();
            for (Action action : List.of(first, second)) {
                results.add(workers.submit(() -> {
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new AssertionError("Concurrent requests did not start");
                    }
                    return action.run().andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> result : results) {
                statuses.add(result.get(10, TimeUnit.SECONDS));
            }
            return statuses;
        }
    }

    private record Account(UUID id, String bearer) {}

    @FunctionalInterface
    private interface Action {
        ResultActions run() throws Exception;
    }
}
