package com.creatorhub.admin;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.creatorhub.auth.mail.AuthMail;
import com.creatorhub.auth.security.AccessIdentity;
import com.creatorhub.user.AccountAuthorityLock;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.HttpHeaders.ORIGIN;
import static org.springframework.http.HttpHeaders.SET_COOKIE;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "creatorhub.authorization.max-page-size=10")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Testcontainers
class AdministrationIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-bookworm");

    private static final String AUTH = "/api/v1/auth";
    private static final String ADMIN = "/api/v1/admin";
    private static final String MODERATION = "/api/v1/moderation/users";
    private static final String PASSWORD = "a local test-only passphrase";
    private static final String REASON = "Automated account enforcement test";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient jdbc;
    @Autowired PasswordEncoder passwords;
    @Autowired JwtDecoder decoder;
    @Autowired AccessIdentity identity;
    @Autowired AccountAuthorityLock writeLock;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean Clock clock;
    @MockitoBean AuthMail mail;

    private String passwordHash;
    private Instant now;

    @BeforeEach
    void resetFixtures() {
        // This connection is owned by the disposable Testcontainers PostgreSQL instance.
        jdbc.sql("truncate users cascade").update();
        passwordHash = passwords.encode(PASSWORD);
        now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        when(clock.instant()).thenAnswer(invocation -> Instant.now());
    }

    @Test
    void accessMatrixUsesCurrentRolesAndPreservesSessionOwnership() throws Exception {
        Fixture user = active("ordinary");
        Fixture creator = active("creator", "CREATOR");
        Fixture moderator = active("moderator", "MODERATOR");
        Fixture admin = active("administrator", "ADMIN");
        Fixture multi = active("multiple", "CREATOR", "MODERATOR");
        var userGrant = login(user);
        var creatorGrant = login(creator);
        var moderatorGrant = login(moderator);
        var adminGrant = login(admin);
        var multiGrant = login(multi);

        mvc.perform(get(ADMIN + "/overview")).andExpect(status().isUnauthorized());
        mvc.perform(get(ADMIN + "/financial-overview")).andExpect(status().isUnauthorized());
        mvc.perform(get(MODERATION)).andExpect(status().isUnauthorized());
        mvc.perform(get(ADMIN + "/bootstrap")).andExpect(status().isUnauthorized());
        for (Grant grant : List.of(userGrant, creatorGrant, moderatorGrant, adminGrant, multiGrant)) {
            read(AUTH + "/me", grant).andExpect(status().isOk());
            read(AUTH + "/sessions", grant).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        }
        for (Grant grant : List.of(userGrant, creatorGrant, moderatorGrant, multiGrant)) {
            read(ADMIN + "/overview", grant).andExpect(status().isForbidden());
            read(ADMIN + "/financial-overview", grant).andExpect(status().isForbidden());
            read(ADMIN + "/audit-logs", grant).andExpect(status().isForbidden());
            write(put(userPath(user) + "/roles"), grant, Map.of("roles", List.of("USER", "ADMIN")))
                    .andExpect(status().isForbidden());
            write(post(userPath(user) + "/ban"), grant, Map.of("reason", REASON))
                    .andExpect(status().isForbidden());
        }
        for (Grant grant : List.of(userGrant, creatorGrant)) {
            read(MODERATION, grant).andExpect(status().isForbidden());
            write(post(MODERATION + "/" + user.id() + "/suspend"), grant, suspension(now.plusSeconds(60)))
                    .andExpect(status().isForbidden());
        }
        read(ADMIN + "/overview", adminGrant).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(5))
                .andExpect(jsonPath("$.publishedCreators").value(0))
                .andExpect(jsonPath("$.publishedPosts").value(0))
                .andExpect(jsonPath("$.openCases").value(0))
                .andExpect(jsonPath("$.inReviewCases").value(0))
                .andExpect(jsonPath("$.recentlyResolvedCases").value(0))
                .andExpect(jsonPath("$.activePaidMemberships").doesNotExist());
        read(ADMIN + "/financial-overview", adminGrant).andExpect(status().isOk())
                .andExpect(jsonPath("$.availability").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.membershipAvailability").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.currencies").isEmpty());
        read(ADMIN + "/financial-overview?from=2025-01-01", adminGrant)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_date_range"));
        read(MODERATION, moderatorGrant).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(user.id().toString()));
        read(MODERATION, adminGrant).andExpect(status().isOk());
        assertThat(authorities(adminGrant)).containsExactlyInAnyOrder("ROLE_ADMIN", "ROLE_MODERATOR", "ROLE_USER");
        assertThat(authorities(creatorGrant)).containsExactlyInAnyOrder("ROLE_CREATOR", "ROLE_USER");
        assertThat(authorities(multiGrant)).containsExactlyInAnyOrder("ROLE_CREATOR", "ROLE_MODERATOR", "ROLE_USER");

        String ownedByAnother = body(read(AUTH + "/sessions", userGrant).andReturn()).get(0).get("id").asString();
        mvc.perform(security(delete(AUTH + "/sessions/" + ownedByAnother), adminGrant))
                .andExpect(status().isNotFound());
        mvc.perform(security(delete(AUTH + "/sessions/" + ownedByAnother), creatorGrant))
                .andExpect(status().isNotFound());
        read(AUTH + "/sessions", userGrant).andExpect(jsonPath("$[0].id").value(ownedByAnother));
    }

    @Test
    void operationalOverviewCountsVisiblePublicationAndCurrentModerationWork() throws Exception {
        Fixture admin = active("operations_admin", "ADMIN");
        Fixture creator = active("operations_creator", "CREATOR");
        Fixture hidden = active("operations_hidden", "CREATOR");
        jdbc.sql("""
                insert into creator_profiles(user_id, slug, display_name, tagline, about, publication_status,
                    onboarding_rules_version, onboarding_accepted_at, published_at, platform_hidden_at)
                values (?, 'operations-creator', 'Visible', 'Tagline', 'About', 'PUBLISHED', 'test', now(), now(), null),
                       (?, 'operations-hidden', 'Hidden', 'Tagline', 'About', 'PUBLISHED', 'test', now(), now(), now())
                """).params(creator.id(), hidden.id()).update();
        jdbc.sql("""
                insert into posts(creator_id, slug, title, content, status, first_published_at, published_at, platform_hidden_at)
                select id, 'visible-post', 'Visible post', '[{}]'::jsonb, 'PUBLISHED', now(), now(), null from creator_profiles
                union all select id, 'hidden-post', 'Hidden post', '[{}]'::jsonb, 'PUBLISHED', now(), now(), now()
                    from creator_profiles where user_id = ?
                """).param(creator.id()).update();
        jdbc.sql("""
                insert into moderation_cases(id, target_type, target_id, owner_user_id, status,
                    assignee_user_id, created_at, resolved_at, resolution_reason)
                values (gen_random_uuid(), 'USER', ?, ?, 'OPEN', null, now(), null, null),
                       (gen_random_uuid(), 'USER', ?, ?, 'IN_REVIEW', ?, now(), null, null),
                       (gen_random_uuid(), 'USER', ?, ?, 'RESOLVED', ?, now()-interval '2 days', now()-interval '1 day', 'Resolution reason'),
                       (gen_random_uuid(), 'USER', ?, ?, 'RESOLVED', ?, now()-interval '33 days', now()-interval '31 days', 'Earlier resolution'),
                       (gen_random_uuid(), 'USER', ?, ?, 'DISMISSED', ?, now()-interval '1 day', now(), 'Dismissal reason')
                """).params(creator.id(), creator.id(), hidden.id(), hidden.id(), admin.id(),
                        creator.id(), creator.id(), admin.id(), creator.id(), creator.id(), admin.id(),
                        hidden.id(), hidden.id(), admin.id()).update();

        read(ADMIN + "/overview", login(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.publishedCreators").value(1))
                .andExpect(jsonPath("$.publishedPosts").value(1))
                .andExpect(jsonPath("$.openCases").value(1))
                .andExpect(jsonPath("$.inReviewCases").value(1))
                .andExpect(jsonPath("$.recentlyResolvedCases").value(1));
    }

    @Test
    void paginatesAndFiltersUsersWithStableOrderAndSafeData() throws Exception {
        Grant admin = login(active("root", "ADMIN"));
        Fixture first = fixture("needle_alpha", "Display A", "ACTIVE");
        Fixture second = fixture("needle_beta", "Display B", "ACTIVE", "MODERATOR");
        Fixture pending = fixture("unverified", "Needle for search", "PENDING_VERIFICATION");
        jdbc.sql("update users set created_at = timestamp '2025-01-01', updated_at = timestamp '2025-01-01'").update();

        var firstPage = body(mvc.perform(get(ADMIN + "/users").param("query", "NEEDLE")
                        .param("status", "ACTIVE").param("size", "1").header(AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].email").doesNotExist()).andReturn());
        var secondPage = body(mvc.perform(get(ADMIN + "/users").param("query", "NEEDLE").param("status", "ACTIVE")
                        .param("page", "1").param("size", "1").header(AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk()).andReturn());
        assertThat(List.of(firstPage.get("items").get(0).get("id").asString(),
                secondPage.get("items").get(0).get("id").asString()))
                .containsExactlyElementsOf(List.of(first.id().toString(), second.id().toString())
                        .stream().sorted(java.util.Comparator.reverseOrder()).toList());
        mvc.perform(get(ADMIN + "/users").param("query", "needle").param("role", "MODERATOR")
                        .header(AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.size").value(10))
                .andExpect(jsonPath("$.items[0].id").value(second.id().toString())).andExpect(jsonPath("$.total").value(1));
        mvc.perform(get(ADMIN + "/users").param("query", "for SEARCH").header(AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value(pending.id().toString()))
                .andExpect(jsonPath("$.items[0].emailVerified").value(false));
        mvc.perform(get(ADMIN + "/users").param("query", "%").header(AUTHORIZATION, bearer(admin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get(ADMIN + "/users").param("size", "11").header(AUTHORIZATION, bearer(admin)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_pagination"));
        mvc.perform(get(ADMIN + "/users").param("query", "a".repeat(101)).header(AUTHORIZATION, bearer(admin)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("validation_failed"));
        read(userPath(pending), admin).andExpect(status().isOk())
                .andExpect(jsonPath("$.email").doesNotExist()).andExpect(jsonPath("$.passwordHash").doesNotExist());
    }

    @Test
    void roleReplacementRequiresCsrfValidTransitionsAndRevokesAffectedSessions() throws Exception {
        Fixture operator = active("root", "ADMIN");
        Fixture ordinary = active("ordinary");
        Fixture creator = active("creator", "CREATOR");
        Grant admin = login(operator);
        Grant before = login(ordinary);

        mvc.perform(put(userPath(ordinary) + "/roles").header(AUTHORIZATION, bearer(admin))
                        .contentType(APPLICATION_JSON).content("{\"roles\":[\"USER\",\"MODERATOR\"]}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("csrf_invalid"));
        mvc.perform(security(put(userPath(ordinary) + "/roles"), admin).header(ORIGIN, "https://untrusted.example")
                        .contentType(APPLICATION_JSON).content("{\"roles\":[\"USER\",\"MODERATOR\"]}"))
                .andExpect(status().isForbidden());
        for (var invalid : List.of(List.of("USER", "BOGUS"), List.of("USER", "USER"))) {
            write(put(userPath(ordinary) + "/roles"), admin, Map.of("roles", invalid))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("validation_failed"));
        }
        write(put(userPath(ordinary) + "/roles"), admin, Map.of("roles", List.of("USER", 2)))
                .andExpect(status().isBadRequest());
        write(put(userPath(ordinary) + "/roles"), admin, Map.of("roles", List.of("MODERATOR")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("role_transition_invalid"));
        write(put(userPath(ordinary) + "/roles"), admin, Map.of("roles", List.of("USER", "CREATOR")))
                .andExpect(status().isConflict());
        write(put(userPath(creator) + "/roles"), admin, Map.of("roles", List.of("USER", "MODERATOR")))
                .andExpect(status().isConflict());
        write(put(userPath(operator) + "/roles"), admin, Map.of("roles", List.of("USER")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("self_administration_forbidden"));
        assertThat(auditFor(ordinary)).isZero();

        write(put(userPath(ordinary) + "/roles"), admin, Map.of("roles", List.of("USER", "MODERATOR")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.roles.length()").value(2));
        read(userPath(ordinary) + "/roles", admin).andExpect(jsonPath("$.roles.length()").value(2));
        read(AUTH + "/me", before).andExpect(status().isUnauthorized());
        refresh(before).andExpect(status().isUnauthorized());
        Grant promoted = login(ordinary);
        read(MODERATION, promoted).andExpect(status().isOk());
        write(put(userPath(ordinary) + "/roles"), admin, Map.of("roles", List.of("MODERATOR", "USER")))
                .andExpect(status().isOk());
        read(MODERATION, promoted).andExpect(status().isOk());
        assertThat(auditFor(ordinary)).isEqualTo(1);
        write(put(userPath(ordinary) + "/roles"), admin, Map.of("roles", List.of("USER"))).andExpect(status().isOk());
        read(MODERATION, promoted).andExpect(status().isUnauthorized());
        read(MODERATION, login(ordinary)).andExpect(status().isForbidden());
        assertThat(auditFor(ordinary)).isEqualTo(2);
    }

    @Test
    void accountEnforcementRevokesSessionsAndPreservesHistoryAndVerification() throws Exception {
        Fixture operator = active("root", "ADMIN");
        Fixture user = active("restricted");
        Fixture pending = fixture("pending", "Pending", "PENDING_VERIFICATION");
        Fixture deactivated = fixture("deactivated", "Deactivated", "DEACTIVATED");
        Fixture legacy = fixture("legacy", "Unproven legacy status", "SUSPENDED");
        Grant admin = login(operator);
        Grant session = login(user);
        write(post(AUTH + "/forgot-password"), session, Map.of("email", user.email())).andExpect(status().isAccepted());
        ArgumentCaptor<String> reset = ArgumentCaptor.forClass(String.class);
        verify(mail).reset(eq(user.email()), reset.capture());

        write(post(userPath(operator) + "/suspend"), admin, suspension(now.plusSeconds(3600)))
                .andExpect(status().isConflict());
        write(post(userPath(user) + "/suspend"), admin, suspension(now)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("suspension_expiry_invalid"));
        write(post(userPath(user) + "/suspend"), admin, Map.of("expiresAt", now.plusSeconds(60).toString(),
                        "reason", "Hidden" + Character.MIN_VALUE + "control character")).andExpect(status().isBadRequest());
        write(post(userPath(user) + "/suspend"), admin, suspension(now.plusSeconds(3600)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUSPENDED"))
                .andExpect(jsonPath("$.emailVerified").value(true)).andExpect(jsonPath("$.restrictions[0].state").value("ACTIVE"));
        read(AUTH + "/me", session).andExpect(status().isUnauthorized());
        refresh(session).andExpect(status().isUnauthorized());
        loginAttempt(user, session.csrf()).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("invalid_credentials"));
        write(post(AUTH + "/reset-password"), new Grant(null, session.csrf(), null), Map.of("token", reset.getValue(),
                        "password", "an unrelated new test passphrase", "passwordConfirmation", "an unrelated new test passphrase"))
                .andExpect(status().isBadRequest());
        write(post(userPath(user) + "/ban"), admin, Map.of("reason", REASON))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("BANNED"))
                .andExpect(jsonPath("$.restrictions[?(@.state == 'REVOKED')]").isNotEmpty());
        for (Fixture ineligible : List.of(deactivated, pending, legacy)) {
            write(post(userPath(ineligible) + "/restore"), admin, Map.of("reason", REASON))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("account_status_conflict"));
            assertThat(auditFor(ineligible)).isZero();
        }
        write(post(userPath(legacy) + "/ban"), admin, Map.of("reason", REASON)).andExpect(status().isConflict());
        write(post(userPath(user) + "/restore"), admin, Map.of("reason", REASON))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.restrictions[?(@.state == 'REVOKED')]", hasSize(2)));
        refresh(session).andExpect(status().isUnauthorized());
        read(AUTH + "/me", login(user)).andExpect(status().isOk());

        mvc.perform(get(ADMIN + "/audit-logs").header(AUTHORIZATION, bearer(admin)).param("action", "USER_SUSPENDED")
                        .param("actorId", operator.id().toString()).param("targetId", user.id().toString())
                        .param("from", now.minusSeconds(1).toString()).param("to", now.plusSeconds(60).toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].actorId").value(operator.id().toString()))
                .andExpect(jsonPath("$.items[0].targetId").value(user.id().toString()))
                .andExpect(jsonPath("$.items[0].metadata.reason").value(REASON))
                .andExpect(jsonPath("$.items[0].metadata.revokedSessions").value(1))
                .andExpect(jsonPath("$.items[0].metadata.email").doesNotExist());
        mvc.perform(get(ADMIN + "/audit-logs").header(AUTHORIZATION, bearer(admin))
                        .param("targetId", user.id().toString()).param("size", "2").param("page", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.total").value(5));
        mvc.perform(get(ADMIN + "/audit-logs").header(AUTHORIZATION, bearer(admin))
                        .param("from", now.plusSeconds(60).toString()).param("to", now.toString()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_date_range"));
        mvc.perform(security(delete(ADMIN + "/audit-logs/" + UUID.randomUUID()), admin))
                .andExpect(status().isForbidden());
    }

    @Test
    void moderatorCannotTargetPrivilegedAccountsAndExpiresSuspensionsWithoutJob() throws Exception {
        Fixture owner = active("owner", "ADMIN");
        Fixture mod = active("moderator", "MODERATOR");
        Fixture creator = active("creator", "CREATOR");
        Fixture user = active("ordinary");
        Grant moderator = login(mod);
        Grant original = login(user);
        for (Fixture account : List.of(owner, mod, creator)) {
            read(MODERATION + "/" + account.id(), moderator).andExpect(status().isNotFound());
            write(post(MODERATION + "/" + account.id() + "/suspend"), moderator, suspension(now.plusSeconds(60)))
                    .andExpect(status().isNotFound());
        }
        write(post(MODERATION + "/" + user.id() + "/suspend"), moderator, suspension(now.plus(Duration.ofDays(8))))
                .andExpect(status().isBadRequest());
        write(post(MODERATION + "/" + user.id() + "/suspend"), moderator, suspension(now.plusSeconds(30)))
                .andExpect(status().isOk());
        when(clock.instant()).thenReturn(now.plusSeconds(31));
        read(MODERATION + "/" + user.id(), moderator).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE")).andExpect(jsonPath("$.restrictions[0].state").value("EXPIRED"));
        refresh(original).andExpect(status().isUnauthorized());
        read(AUTH + "/me", login(user)).andExpect(status().isOk());
        write(post(MODERATION + "/" + user.id() + "/suspend"), moderator, suspension(now.plusSeconds(90)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.restrictions[?(@.state == 'EXPIRED')]").isNotEmpty());
    }

    @Test
    void concurrentDemotionsAndRestrictionsKeepOneAdministrator() throws Exception {
        Fixture first = active("first", "ADMIN");
        Fixture second = active("second", "ADMIN");
        Grant firstGrant = login(first);
        Grant secondGrant = login(second);
        try (var executor = Executors.newFixedThreadPool(2)) {
            List<Future<MvcResult>> outcomes = new ArrayList<>();
            new TransactionTemplate(transactions).executeWithoutResult(transaction -> {
                writeLock.acquire();
                outcomes.add(executor.submit(() -> write(put(userPath(second) + "/roles"), firstGrant,
                        Map.of("roles", List.of("USER"))).andReturn()));
                outcomes.add(executor.submit(() -> write(post(userPath(first) + "/ban"), secondGrant,
                        Map.of("reason", REASON)).andReturn()));
                waitForBlockedWriters(2);
            });
            List<Integer> statuses = new ArrayList<>();
            for (Future<MvcResult> outcome : outcomes) {
                statuses.add(outcome.get(10, TimeUnit.SECONDS).getResponse().getStatus());
            }
            assertThat(statuses).containsExactlyInAnyOrder(200, 401);
        }
        assertThat(jdbc.sql("""
                select count(*) from users u join user_roles ur on ur.user_id = u.id join roles r on r.id = ur.role_id
                where u.status = 'ACTIVE' and r.name = 'ADMIN'
                """).query(Long.class).single()).isEqualTo(1);
        assertThat(auditFor(first) + auditFor(second)).isEqualTo(1);
    }

    @Test
    void databaseAuditFailureRollsBackRestrictionAndSessionRevocation() throws Exception {
        Grant admin = login(active("root", "ADMIN"));
        Fixture target = active("target");
        Grant original = login(target);
        jdbc.sql("alter table audit_logs add constraint ck_test_target check (target_id <> '" + target.id() + "'::uuid)")
                .update();
        try {
            write(post(userPath(target) + "/suspend"), admin, suspension(now.plusSeconds(60)))
                    .andExpect(status().isInternalServerError()).andExpect(jsonPath("$.code").value("internal_error"));
            read(userPath(target), admin).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"))
                    .andExpect(jsonPath("$.restrictions.length()").value(0));
            read(AUTH + "/me", original).andExpect(status().isOk());
            assertThat(auditFor(target)).isZero();
        } finally {
            jdbc.sql("alter table audit_logs drop constraint ck_test_target").update();
        }
    }

    private Fixture active(String username, String... extraRoles) {
        return fixture(username, username, "ACTIVE", extraRoles);
    }

    private Fixture fixture(String username, String name, String state, String... extraRoles) {
        UUID id = UUID.randomUUID();
        String email = username + "@example.test";
        jdbc.sql("insert into users(id, email, username, password_hash, status) values(?, ?, ?, ?, ?)")
                .params(id, email, username, passwordHash, state).update();
        jdbc.sql("insert into user_profiles(user_id, display_name) values(?, ?)").params(id, name).update();
        var assigned = new ArrayList<>(List.of(extraRoles));
        assigned.add("USER");
        for (String role : assigned) {
            jdbc.sql("insert into user_roles(user_id, role_id) select ?, id from roles where name = ?")
                    .params(id, role).update();
        }
        return new Fixture(id, email);
    }

    private Csrf csrf() throws Exception {
        MvcResult response = mvc.perform(get(AUTH + "/csrf")).andExpect(status().isOk()).andReturn();
        return new Csrf(cookie(response, "CH-API-XSRF"), body(response).get("token").asString());
    }

    private Grant login(Fixture fixture) throws Exception {
        Csrf csrf = csrf();
        MvcResult result = loginAttempt(fixture, csrf).andExpect(status().isOk()).andReturn();
        return new Grant(body(result).get("accessToken").asString(), csrf, cookie(result, "CH-REFRESH"));
    }

    private ResultActions loginAttempt(Fixture fixture, Csrf csrf) throws Exception {
        return write(post(AUTH + "/login"), new Grant(null, csrf, null),
                Map.of("email", fixture.email(), "password", PASSWORD));
    }

    private ResultActions refresh(Grant grant) throws Exception {
        return mvc.perform(security(post(AUTH + "/refresh").cookie(grant.refresh()), new Grant(null, grant.csrf(), null)));
    }

    private List<String> authorities(Grant grant) {
        return identity.convert(decoder.decode(grant.token())).getAuthorities().stream()
                .map(org.springframework.security.core.GrantedAuthority::getAuthority).toList();
    }

    private ResultActions read(String path, Grant grant) throws Exception {
        return mvc.perform(get(path).header(AUTHORIZATION, bearer(grant)));
    }

    private ResultActions write(MockHttpServletRequestBuilder request, Grant grant, Map<String, ?> payload) throws Exception {
        return mvc.perform(security(request, grant).contentType(APPLICATION_JSON).content(json.writeValueAsString(payload)));
    }

    private MockHttpServletRequestBuilder security(MockHttpServletRequestBuilder request, Grant grant) {
        request.cookie(grant.csrf().cookie()).header("X-XSRF-TOKEN", grant.csrf().token());
        if (grant.token() != null) {
            request.header(AUTHORIZATION, bearer(grant));
        }
        return request;
    }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsByteArray());
    }

    private static Cookie cookie(MvcResult result, String name) {
        String header = result.getResponse().getHeaders(SET_COOKIE).stream()
                .filter(value -> value.startsWith(name + "=")).findFirst().orElseThrow();
        return new Cookie(name, header.substring(name.length() + 1).split(";", 2)[0]);
    }

    private String bearer(Grant grant) {
        return "Bearer " + grant.token();
    }

    private String userPath(Fixture fixture) {
        return ADMIN + "/users/" + fixture.id();
    }

    private Map<String, String> suspension(Instant expiresAt) {
        return Map.of("reason", REASON, "expiresAt", expiresAt.toString());
    }

    private long auditFor(Fixture fixture) {
        return jdbc.sql("select count(*) from audit_logs where target_id = ?").param(fixture.id()).query(Long.class).single();
    }

    private void waitForBlockedWriters(int expected) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            int blocked = jdbc.sql("select count(*) from pg_locks where locktype = 'advisory' and not granted")
                    .query(Integer.class).single();
            if (blocked == expected) {
                return;
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for concurrent commands", exception);
            }
        }
        throw new AssertionError("Both administrative requests must enter the write transaction");
    }

    private record Fixture(UUID id, String email) {}
    private record Csrf(Cookie cookie, String token) {}
    private record Grant(String token, Csrf csrf, Cookie refresh) {}
}
