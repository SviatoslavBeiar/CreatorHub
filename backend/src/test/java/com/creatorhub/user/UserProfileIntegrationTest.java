package com.creatorhub.user;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.creatorhub.auth.security.AccessTokens;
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
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.HttpHeaders.CACHE_CONTROL;
import static org.springframework.http.HttpHeaders.SET_COOKIE;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Testcontainers
class UserProfileIntegrationTest {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-bookworm");

    private static final String USERS = "/api/v1/users";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient jdbc;
    @Autowired AccessTokens tokens;

    @BeforeEach
    void resetFixtures() {
        jdbc.sql("truncate users cascade").update();
    }

    @Test
    void ownerCanEditClearAndReorderProfileWithoutChangingAccountSecurity() throws Exception {
        UUID user = profile("owner_name", "Original name", "PRIVATE", "ACTIVE");
        String bearer = token(user);

        mvc.perform(protectedRequest(get(USERS + "/me"), bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(user.toString()))
                .andExpect(jsonPath("$.email").value("owner_name@example.test"))
                .andExpect(jsonPath("$.visibility").value("PRIVATE"))
                .andExpect(jsonPath("$.avatarUrl").doesNotExist())
                .andExpect(header().string(CACHE_CONTROL, org.hamcrest.Matchers.containsString("no-store")));
        mvc.perform(get(USERS + "/owner_name")).andExpect(status().isNotFound());

        update(bearer, """
                {"username":" New_Owner ","displayName":"  New name  ","bio":"<b>Plain text</b>",
                 "location":"  Lisbon ","visibility":"PUBLIC","socialLinks":[
                   {"platform":"WEBSITE","url":"HTTPS://example.test/first"},
                   {"platform":"GITHUB","url":"https://github.com/example"}
                 ]}
                """).andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("owner_name@example.test"))
                .andExpect(jsonPath("$.username").value("new_owner"))
                .andExpect(jsonPath("$.displayName").value("New name"))
                .andExpect(jsonPath("$.bio").value("<b>Plain text</b>"))
                .andExpect(jsonPath("$.location").value("Lisbon"))
                .andExpect(jsonPath("$.socialLinks[0].platform").value("WEBSITE"))
                .andExpect(jsonPath("$.socialLinks[0].url").value("https://example.test/first"))
                .andExpect(jsonPath("$.socialLinks[1].platform").value("GITHUB"));
        mvc.perform(get(USERS + "/owner_name")).andExpect(status().isNotFound());
        mvc.perform(get(USERS + "/by-username/NEW_OWNER")).andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("New name"))
                .andExpect(jsonPath("$.id").doesNotExist())
                .andExpect(jsonPath("$.email").doesNotExist())
                .andExpect(jsonPath("$.roles").doesNotExist())
                .andExpect(jsonPath("$.visibility").doesNotExist())
                .andExpect(jsonPath("$.createdAt").doesNotExist());

        update(bearer, """
                {"bio":null,"location":" ","socialLinks":[
                   {"platform":"GITHUB","url":"https://github.com/example"},
                   {"platform":"WEBSITE","url":"https://example.test/first"}
                ]}
                """).andExpect(status().isOk())
                .andExpect(jsonPath("$.bio").doesNotExist())
                .andExpect(jsonPath("$.location").doesNotExist())
                .andExpect(jsonPath("$.socialLinks[0].platform").value("GITHUB"));
        update(bearer, """
                {"socialLinks":[]}
                """).andExpect(status().isOk()).andExpect(jsonPath("$.socialLinks").isEmpty());
        assertThat(jdbc.sql("select status from users where id = ?").param(user).query(String.class).single())
                .isEqualTo("ACTIVE");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"displayName\":null}", "{\"displayName\":88}", "{\"displayName\":\" \"}",
            "{\"visibility\":\"ANYONE\"}", "{\"username\":\" Administrator \"}", "{\"username\":\"bad-name\"}",
            "{\"roles\":[\"ADMIN\"]}", "{\"id\":\"6e611c38-0cf4-4502-a28e-fdc4b508a103\"}",
            "{\"email\":\"other@example.test\"}", "{\"status\":\"ACTIVE\"}",
            "{\"displayName\":\"first\",\"displayName\":\"duplicate\"}",
            "{\"socialLinks\":[{\"platform\":\"GITHUB\",\"url\":\"javascript:alert(1)\"}]}",
            "{\"socialLinks\":[{\"platform\":\"WEBSITE\",\"url\":\"https://user:pass@example.test\"}]}",
            "{\"socialLinks\":[{\"platform\":\"WEBSITE\",\"url\":\"https://example.test\"},{\"platform\":\"OTHER\",\"url\":\"https://EXAMPLE.test\"}]}",
            "{\"socialLinks\":[{\"platform\":\"WEBSITE\",\"platform\":\"OTHER\",\"url\":\"https://example.test\"}]}",
            "{}{}"
    })
    void rejectsMalformedAndUnauthorizedFields(String request) throws Exception {
        String bearer = token(profile("owner_name", "Original", "PRIVATE", "ACTIVE"));
        update(bearer, request).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("validation_failed"));
        mvc.perform(protectedRequest(get(USERS + "/me"), bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("Original"));
    }

    @Test
    void requiresCsrfAndAuthenticationAndCapsSocialLinks() throws Exception {
        String bearer = token(profile("owner_name", "Original", "PRIVATE", "ACTIVE"));
        mvc.perform(get(USERS + "/me")).andExpect(status().isUnauthorized());
        mvc.perform(protectedRequest(patch(USERS + "/me/profile"), bearer)
                        .contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("csrf_invalid"));
        mvc.perform(withCsrf(patch(USERS + "/me/profile")).contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());

        var links = new ArrayList<Map<String, String>>();
        for (int i = 0; i < 9; i++) {
            links.add(Map.of("platform", "WEBSITE", "url", "https://example.test/" + i));
        }
        update(bearer, json.writeValueAsString(Map.of("socialLinks", links))).andExpect(status().isBadRequest());
    }

    @Test
    void filtersBeforePaginationUsingSamePrivacyAndEffectiveStatusAsDirectReads() throws Exception {
        profile("alice_1", "Team Alpha", "PUBLIC", "ACTIVE");
        profile("alice_2", "Team Bravo", "REGISTERED_USERS", "ACTIVE");
        profile("alice_3", "Team Charlie", "PRIVATE", "ACTIVE");
        profile("alice_4", "Team Delta", "PUBLIC", "BANNED");
        profile("alice_5", "Team Echo", "PUBLIC", "PENDING_VERIFICATION");
        UUID expired = profile("alice_6", "Team Foxtrot", "PUBLIC", "SUSPENDED");
        jdbc.sql("update users set suspended_until = now() - interval '1 minute' where id = ?").param(expired).update();
        profile("alice_7", "Team Golf", "PUBLIC", "DEACTIVATED");
        String viewer = token(profile("bob_viewer", "Member", "PRIVATE", "ACTIVE"));

        mvc.perform(get(USERS + "/alice_2")).andExpect(status().isNotFound());
        mvc.perform(protectedRequest(get(USERS + "/alice_2"), viewer)).andExpect(status().isOk());
        mvc.perform(protectedRequest(get(USERS + "/alice_3"), viewer)).andExpect(status().isNotFound());
        mvc.perform(get(USERS + "/alice_4")).andExpect(status().isNotFound());
        mvc.perform(get(USERS + "/alice_6")).andExpect(status().isOk());
        mvc.perform(get(USERS + "/search").param("q", " ALIce ").param("size", "1").param("page", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].username").value("alice_6"));
        mvc.perform(protectedRequest(get(USERS + "/search").param("q", "tEAM").param("size", "2"), viewer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.items[0].username").value("alice_1"))
                .andExpect(jsonPath("$.items[1].username").value("alice_2"))
                .andExpect(jsonPath("$.items[1].email").doesNotExist());
        mvc.perform(get(USERS + "/search").param("q", "a")).andExpect(status().isBadRequest());
        mvc.perform(get(USERS + "/search").param("q", "team").param("size", "51")).andExpect(status().isBadRequest());
    }

    @Test
    void preventsCaseInsensitiveAndConcurrentUsernameCollisions() throws Exception {
        profile("Existing_User", "Reserved by existing user", "PUBLIC", "ACTIVE");
        String first = token(profile("first_owner", "First", "PRIVATE", "ACTIVE"));
        String second = token(profile("second_owner", "Second", "PRIVATE", "ACTIVE"));
        update(first, "{\"username\":\"EXISTING_USER\"}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("username_unavailable"));

        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var one = workers.submit(() -> compete(first, ready, start));
            var two = workers.submit(() -> compete(second, ready, start));
            try {
                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            } finally {
                start.countDown();
            }
            assertThat(List.of(one.get(15, TimeUnit.SECONDS), two.get(15, TimeUnit.SECONDS))).containsExactlyInAnyOrder(200, 409);
        }
    }

    private int compete(String bearer, CountDownLatch ready, CountDownLatch start) throws Exception {
        var request = withCsrf(protectedRequest(patch(USERS + "/me/profile"), bearer))
                .contentType(APPLICATION_JSON).content("{\"username\":\"new_shared_name\"}");
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Profile test did not start.");
        }
        return mvc.perform(request).andReturn().getResponse().getStatus();
    }

    private UUID profile(String username, String displayName, String visibility, String state) {
        UUID id = UUID.randomUUID();
        jdbc.sql("insert into users(id, email, username, status, password_hash) values (?, ?, ?, ?, ?)")
                .params(id, username.toLowerCase(java.util.Locale.ROOT) + "@example.test",
                        username, state, "{test}fixtureonlyencodedhash").update();
        jdbc.sql("insert into user_roles(user_id, role_id) select ?, id from roles where name = 'USER'").param(id).update();
        jdbc.sql("insert into user_profiles(user_id, display_name, visibility) values (?, ?, ?)")
                .params(id, displayName, visibility).update();
        return id;
    }

    private String token(UUID user) {
        UUID session = UUID.randomUUID();
        jdbc.sql("""
                insert into auth_sessions(id, user_id, family_id, created_at, expires_at, last_activity_at)
                values (?, ?, ?, now(), now() + interval '10 minutes', now())
                """).params(session, user, session).update();
        return tokens.issue(user, session, Set.of(GlobalRole.USER), Instant.now());
    }

    private ResultActions update(String bearer, String body) throws Exception {
        return mvc.perform(withCsrf(protectedRequest(patch(USERS + "/me/profile"), bearer))
                .contentType(APPLICATION_JSON).content(body));
    }

    private MockHttpServletRequestBuilder withCsrf(MockHttpServletRequestBuilder request) throws Exception {
        var response = mvc.perform(get("/api/v1/auth/csrf")).andExpect(status().isOk()).andReturn().getResponse();
        String cookieName = "CH-API-XSRF";
        String raw = response.getHeaders(SET_COOKIE).stream().filter(value -> value.startsWith(cookieName + "="))
                .findFirst().orElseThrow().substring(cookieName.length() + 1).split(";", 2)[0];
        String token = json.readTree(response.getContentAsByteArray()).get("token").asString();
        return request.cookie(new Cookie(cookieName, raw)).header("X-XSRF-TOKEN", token);
    }

    private static MockHttpServletRequestBuilder protectedRequest(MockHttpServletRequestBuilder request, String bearer) {
        return request.header(AUTHORIZATION, "Bearer " + bearer);
    }
}
