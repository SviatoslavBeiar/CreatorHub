package com.creatorhub.moderation;

import com.creatorhub.auth.security.AccessTokens;
import com.creatorhub.notification.NotificationJobs;
import com.creatorhub.user.GlobalRole;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.HttpHeaders.SET_COOKIE;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Testcontainers
class ContentModerationIntegrationTest {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-bookworm");
    private static final String REPORTS = "/api/v1/reports";
    private static final String CASES = "/api/v1/moderation/cases";
    private static final String REASON = "Reviewed the report and its policy context.";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient jdbc;
    @Autowired AccessTokens access;
    @Autowired NotificationJobs notifications;

    @BeforeEach
    void resetFixtures() {
        jdbc.sql("truncate outbox_events, users cascade").update();
    }

    @Test
    void limitsReportsToAccessibleTargetsAndKeepsReporterHistoryPrivate() throws Exception {
        var first = account("viewer-one");
        var second = account("viewer-two");
        var target = account("reported-user");
        var privateTarget = account("private-user");
        jdbc.sql("update user_profiles set visibility = 'PRIVATE' where user_id = ?").param(privateTarget.id()).update();

        mvc.perform(get(REPORTS)).andExpect(status().isUnauthorized());
        auth(post(REPORTS).contentType(APPLICATION_JSON).content(json.writeValueAsString(report(target.username()))), first)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("csrf_invalid"));
        write(REPORTS, first, report(privateTarget.username())).andExpect(status().isNotFound());
        write(REPORTS, first, report("missing_username")).andExpect(status().isNotFound());
        write(REPORTS, first, report(target.username())).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("OPEN")).andExpect(jsonPath("$.reporterId").doesNotExist());
        write(REPORTS, first, report(target.username())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("duplicate_report"));
        write(REPORTS, second, Map.of("targetType", "USER", "targetUsername", target.username(), "category", "OTHER"))
                .andExpect(status().isCreated());

        auth(get(REPORTS), target).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        auth(get(REPORTS), first).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].targetType").value("USER"))
                .andExpect(jsonPath("$.items[0].targetId").doesNotExist())
                .andExpect(jsonPath("$.items[0].explanation").doesNotExist());
        auth(get(CASES), first).andExpect(status().isForbidden());
        assertThat(jdbc.sql("select count(*) from moderation_cases").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void filtersAndAssignsCasesAndRecordsOnlyOneTerminalDecision() throws Exception {
        var reporter = account("reporter");
        var target = account("target");
        var moderator = account("moderator", "MODERATOR");
        var other = account("other-moderator", "MODERATOR");
        var admin = account("administrator", "ADMIN");
        write(REPORTS, reporter, report(target.username())).andExpect(status().isCreated());
        UUID caseId = caseFor(target.id());
        String path = CASES + "/" + caseId;
        auth(get(CASES).param("status", "OPEN").param("targetType", "USER").param("category", "SPAM")
                .param("query", caseId.toString()).param("from", "2020-01-01T00:00:00Z")
                .param("to", "2090-01-01T00:00:00Z"), moderator)
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].reportCount").value(1));
        auth(get(CASES).param("query", "123"), moderator).andExpect(status().isBadRequest());
        auth(get(CASES).param("size", "101"), moderator).andExpect(status().isBadRequest());
        auth(get(path), moderator).andExpect(status().isOk())
                .andExpect(jsonPath("$.reports.items[0].reporterId").value(reporter.id().toString()));
        write(path + "/resolve", moderator, Map.of("reason", REASON)).andExpect(status().isConflict());
        write(path + "/assign", moderator, Map.of("assigneeId", other.id())).andExpect(status().isForbidden());
        write(path + "/assign", moderator, Map.of()).andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.status").value("IN_REVIEW"))
                .andExpect(jsonPath("$.summary.assigneeId").value(moderator.id().toString()));
        write(path + "/assign", admin, Map.of("assigneeId", other.id())).andExpect(status().isOk());
        write(path + "/dismiss", moderator, Map.of("reason", REASON)).andExpect(status().isConflict());
        write(path + "/resolve", other, Map.of("reason", "too short")).andExpect(status().isBadRequest());
        assertThat(race(() -> write(path + "/resolve", other, Map.of("reason", REASON)),
                () -> write(path + "/dismiss", other, Map.of("reason", REASON)))).containsExactlyInAnyOrder(200, 409);

        assertThat(jdbc.sql("""
                select count(*) from moderation_actions where case_id = ? and kind in ('RESOLVED', 'DISMISSED')
                """).param(caseId).query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("""
                select count(*) from audit_logs where metadata->>'caseId' = ?
                """).param(caseId.toString()).query(Long.class).single()).isEqualTo(4);
        var item = response(auth(get(REPORTS), reporter).andExpect(status().isOk())).path("items").get(0);
        assertThat(item.path("resolution").asString()).isIn("NO_ACTION", "REVIEW_COMPLETED");
        assertThat(item.has("resolutionReason")).isFalse();
    }

    @Test
    void excludesStaffTargetsFromModeratorSearchAndConcealsOwnCasesEvenFromAdmins() throws Exception {
        var reporter = account("ordinary-reporter");
        var staffTarget = account("target-admin", "ADMIN");
        var moderator = account("scope-moderator", "MODERATOR");
        var otherAdmin = account("other-admin", "ADMIN");
        write(REPORTS, reporter, report(staffTarget.username())).andExpect(status().isCreated());
        UUID caseId = caseFor(staffTarget.id());
        for (var account : List.of(moderator, staffTarget)) {
            auth(get(CASES), account).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
            auth(get(CASES + "/" + caseId), account).andExpect(status().isNotFound());
        }
        auth(get(CASES + "/" + caseId), otherAdmin).andExpect(status().isOk());
        write(CASES + "/" + caseId + "/assign", otherAdmin, Map.of("assigneeId", moderator.id()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void serializesConcurrentIntakeForTheSameCaseAndReporter() throws Exception {
        var one = account("concurrent-reporter");
        var two = account("another-reporter");
        var target = account("concurrent-target");
        assertThat(race(() -> write(REPORTS, one, report(target.username())),
                () -> write(REPORTS, two, report(target.username())))).containsExactly(201, 201);
        var otherTarget = account("another-target");
        assertThat(race(() -> write(REPORTS, one, report(otherTarget.username())),
                () -> write(REPORTS, one, report(otherTarget.username())))).containsExactlyInAnyOrder(201, 409);
        assertThat(jdbc.sql("select count(*) from moderation_cases").query(Long.class).single()).isEqualTo(2);
        assertThat(jdbc.sql("select count(*) from content_reports").query(Long.class).single()).isEqualTo(3);
    }

    @Test
    void hidesAndRestoresPostIndependentlyAndNotifiesOnlyTheCorrectRecipients() throws Exception {
        var owner = account("post-author", "CREATOR");
        var reporter = account("post-reporter");
        var second = account("second-reporter");
        var outsider = account("unrelated-user");
        var moderator = account("content-moderator", "MODERATOR");
        UUID creator = UUID.randomUUID();
        UUID article = UUID.randomUUID();
        jdbc.sql("""
                insert into creator_profiles(id, user_id, slug, display_name, tagline, about,
                    onboarding_rules_version, onboarding_accepted_at, publication_status, published_at)
                values (?, ?, 'case-fixture', 'Moderation fixture', 'Test profile', 'Published fixture',
                    'creator-guidelines-v1', now(), 'PUBLISHED', now())
                """).params(creator, owner.id()).update();
        jdbc.sql("""
                insert into posts(id, creator_id, slug, title, content, status, first_published_at, published_at)
                values (?, ?, 'public-article', 'Published fixture',
                    '[{"type":"paragraph","spans":[{"text":"Private preview must not be copied to staff."}]}]',
                    'PUBLISHED', now(), now())
                """).params(article, creator).update();
        String publicPost = "/api/v1/creators/case-fixture/posts/public-article";
        auth(get(publicPost), reporter).andExpect(status().isOk());
        var report = Map.<String, Object>of("targetType", "POST", "targetId", article, "category", "SPAM",
                "explanation", "Confidential evidence from a reporter.");
        write(REPORTS, reporter, report).andExpect(status().isCreated());
        write(REPORTS, second, report).andExpect(status().isCreated());
        UUID caseId = caseFor(article);
        String path = CASES + "/" + caseId;
        var detail = response(auth(get(path), moderator).andExpect(status().isOk()));
        assertThat(detail.toString()).doesNotContain("Private preview must not be copied to staff.");
        write(path + "/assign", moderator, Map.of()).andExpect(status().isOk());
        write(path + "/resolve", moderator, Map.of("reason", REASON, "action", "HIDE")).andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.platformRestricted").value(true));
        auth(get(publicPost), reporter).andExpect(status().isNotFound());
        assertThat(jdbc.sql("select status from posts where id = ?").param(article).query(String.class).single())
                .isEqualTo("PUBLISHED");
        String ownerWrite = "/api/v1/creators/me/posts/" + article + "/unpublish?version=0";
        write(ownerWrite, owner, Map.of()).andExpect(status().isOk());
        write(path + "/restore", moderator, Map.of("reason", REASON)).andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.platformRestricted").value(false));
        auth(get(publicPost), reporter).andExpect(status().isNotFound());
        write(path + "/restore", moderator, Map.of("reason", REASON)).andExpect(status().isConflict());
        notifications.runOutboxBatch();
        notifications.runOutboxBatch();
        String inbox = "/api/v1/users/me/notifications";
        JsonNode ownerInbox = response(auth(get(inbox), owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2)));
        assertThat(ownerInbox.toString()).contains("PLATFORM_CONTENT_HIDDEN", "PLATFORM_CONTENT_RESTORED")
                .doesNotContain(reporter.id().toString(), second.id().toString(), "Confidential evidence");
        for (var account : List.of(reporter, second)) {
            auth(get(inbox), account).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                    .andExpect(jsonPath("$.items[0].kind").value("REPORT_RESOLVED"))
                    .andExpect(jsonPath("$.items[0].targetPath").value("/reports"));
        }
        auth(get(inbox), outsider).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
    }

    private static Map<String, Object> report(String target) {
        return Map.of("targetUsername", target, "targetType", "USER", "category", "SPAM", "explanation", "Observed repeated spam.");
    }

    private UUID caseFor(UUID target) {
        return jdbc.sql("select id from moderation_cases where target_id = ?").param(target).query(UUID.class).single();
    }

    private Account account(String username, String... additionalRoles) {
        username = username.replace('-', '_');
        UUID user = UUID.randomUUID();
        UUID session = UUID.randomUUID();
        Instant now = Instant.now();
        jdbc.sql("insert into users(id, email, username, password_hash, status) values(?, ?, ?, ?, 'ACTIVE')")
                .params(user, username + "@example.test", username, "{argon2}integrationFixtureOnly").update();
        jdbc.sql("insert into user_profiles(user_id, display_name, visibility) values(?, ?, 'PUBLIC')")
                .params(user, username).update();
        var roles = new ArrayList<>(List.of(additionalRoles));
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
        return new Account(user, username, access.issue(user, session, Set.of(GlobalRole.USER), now));
    }

    private ResultActions write(String path, Account account, Map<String, Object> body) throws Exception {
        var csrf = mvc.perform(get("/api/v1/auth/csrf")).andExpect(status().isOk()).andReturn().getResponse();
        String name = "CH-API-XSRF";
        String value = csrf.getHeader(SET_COOKIE).split(";", 2)[0].substring(name.length() + 1);
        var request = post(path).cookie(new Cookie(name, value))
                .header("X-XSRF-TOKEN", json.readTree(csrf.getContentAsByteArray()).path("token").asString())
                .contentType(APPLICATION_JSON).content(json.writeValueAsString(body));
        return auth(request, account);
    }

    private ResultActions auth(MockHttpServletRequestBuilder request, Account account) throws Exception {
        return mvc.perform(request.header(AUTHORIZATION, "Bearer " + account.bearer()));
    }

    private JsonNode response(ResultActions request) {
        return json.readTree(request.andReturn().getResponse().getContentAsByteArray());
    }

    private List<Integer> race(Request first, Request second) throws Exception {
        var start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var requests = List.of(first, second).stream().map(request -> workers.submit(() -> {
                if (!start.await(5, TimeUnit.SECONDS)) throw new AssertionError("Concurrent requests could not start.");
                return request.submit().andReturn().getResponse().getStatus();
            })).toList();
            start.countDown();
            return List.of(requests.getFirst().get(15, TimeUnit.SECONDS), requests.getLast().get(15, TimeUnit.SECONDS));
        }
    }

    private record Account(UUID id, String username, String bearer) {}

    @FunctionalInterface
    private interface Request {
        ResultActions submit() throws Exception;
    }
}
