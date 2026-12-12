package com.creatorhub.notification;

import com.creatorhub.auth.security.AccessTokens;
import com.creatorhub.shared.outbox.DomainOutbox;
import com.creatorhub.shared.outbox.DomainOutbox.Kind;
import com.creatorhub.user.GlobalRole;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.HttpHeaders.CACHE_CONTROL;
import static org.springframework.http.HttpHeaders.SET_COOKIE;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "creatorhub.notifications.enabled=false")
@ActiveProfiles("test")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Testcontainers
class NotificationIntegrationTest {
    private static final String INBOX = "/api/v1/users/me/notifications";
    private static final String PREFERENCES = "/api/v1/users/me/notification-preferences";
    private static final String HIDDEN_TEXT = "A private discussion body that must never appear in a notification";

    @Container @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-bookworm");

    @Autowired JdbcClient jdbc;
    @Autowired DomainOutbox outbox;
    @Autowired TransactionTemplate transaction;
    @Autowired NotificationJobs jobs;
    @Autowired NotificationStore store;
    @Autowired NotificationRecipients recipients;
    @Autowired NotificationEmail email;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired AccessTokens tokens;
    @Autowired ObjectMapper json;
    @Autowired MockMvc mvc;
    @MockitoBean JavaMailSender mail;

    @BeforeEach
    void clearFixtures() {
        jdbc.sql("truncate outbox_events, users cascade").update();
    }

    @Test
    void committedDeliverySurvivesAStaleClaimAndReadStateIsRecipientOwned() throws Exception {
        Actor recipient = actor("recipient");
        Actor other = actor("other");
        transaction.executeWithoutResult(status -> {
            direct(Kind.ACCOUNT_RESTORED, recipient, "rolled-back");
            status.setRollbackOnly();
        });
        assertThat(count("outbox_events")).isZero();
        transaction.executeWithoutResult(status -> {
            direct(Kind.ACCOUNT_RESTORED, recipient, "committed");
            direct(Kind.ACCOUNT_RESTORED, recipient, "committed");
        });
        assertThat(count("outbox_events")).isEqualTo(1);
        jdbc.sql("""
                update outbox_events set state='PROCESSING', attempts=1, lease_id=gen_random_uuid(),
                    lease_until=now() - interval '1 minute'
                """).update();
        CountDownLatch start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> { start.await(); jobs.runOutboxBatch(); return null; });
            var second = workers.submit(() -> { start.await(); jobs.runOutboxBatch(); return null; });
            start.countDown();
            first.get(15, TimeUnit.SECONDS);
            second.get(15, TimeUnit.SECONDS);
        }
        assertThat(count("notifications")).isEqualTo(1);
        var delivered = read(get(INBOX).param("unread", "true").param("category", "ACCOUNT"), recipient)
                .andExpect(status().isOk()).andExpect(header().string(CACHE_CONTROL, containsString("no-store")))
                .andExpect(jsonPath("$.total").value(1)).andReturn().getResponse();
        String path = INBOX + "/" + json.readTree(delivered.getContentAsByteArray()).path("items").get(0).path("id").asString();
        mvc.perform(get(INBOX)).andExpect(status().isUnauthorized());
        read(get(INBOX), other).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        write(patch(path + "/read"), other, null).andExpect(status().isNotFound());
        read(patch(path + "/read"), recipient).andExpect(status().isForbidden());
        write(patch(path + "/read"), recipient, null).andExpect(status().isNoContent());
        write(patch(path + "/read"), recipient, null).andExpect(status().isNoContent());
        read(get(INBOX + "/unread-count"), recipient).andExpect(jsonPath("$.count").value(0));
        write(patch(path + "/unread"), recipient, null).andExpect(status().isNoContent());
        read(get(INBOX + "/unread-count"), recipient).andExpect(jsonPath("$.count").value(1));
        write(post(INBOX + "/read-all"), recipient, null).andExpect(status().isNoContent());
        transaction.executeWithoutResult(status -> direct(Kind.ACCOUNT_RESTORED, recipient, "later"));
        jobs.runOutboxBatch();
        read(get(INBOX + "/unread-count"), recipient).andExpect(jsonPath("$.count").value(1));
    }

    @Test
    void socialEmittersDeduplicateAndPrivatePostTargetsDisappearAfterWithdrawal() throws Exception {
        Actor creator = actor("studio");
        Actor viewer = actor("reader");
        UUID profile = profile(creator);
        UUID postId = publicPost(profile);
        String like = "/api/v1/posts/" + postId + "/like";
        write(put(like), viewer, null).andExpect(status().isNoContent());
        write(put(like), viewer, null).andExpect(status().isNoContent());
        write(delete(like), viewer, null).andExpect(status().isNoContent());
        write(put(like), viewer, null).andExpect(status().isNoContent());
        write(post("/api/v1/posts/" + postId + "/comments"), viewer,
                Map.of("id", UUID.randomUUID(), "body", HIDDEN_TEXT)).andExpect(status().isCreated());
        write(put("/api/v1/posts/" + postId + "/bookmark"), viewer, null).andExpect(status().isNoContent());
        jobs.runOutboxBatch();
        var active = read(get(INBOX), creator).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(2))
                .andReturn().getResponse().getContentAsString();
        assertThat(active).contains("POST_LIKED", "COMMENT_CREATED").doesNotContain(HIDDEN_TEXT);
        read(get(INBOX), viewer).andExpect(jsonPath("$.total").value(0));
        jdbc.sql("update posts set status='UNPUBLISHED' where id=?").param(postId).update();
        var withdrawn = read(get(INBOX), creator).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(withdrawn).doesNotContain(HIDDEN_TEXT, "/posts/notice-fixture");
    }

    @Test
    void publicationResumesFromABoundedCursorAndUnknownEventsFailPermanently() {
        Actor creator = actor("studio");
        UUID profile = profile(creator);
        UUID postId = publicPost(profile);
        var followers = List.of(actor("first"), actor("second"), actor("third"));
        for (Actor follower : followers) {
            jdbc.sql("insert into creator_follows(creator_id,follower_user_id) values (?,?)")
                    .params(profile, follower.id()).update();
        }
        transaction.executeWithoutResult(status -> outbox.append(Kind.POST_PUBLISHED, postId,
                creator.id(), null, null, "bounded-publication", Instant.now()));

        var boundedWorker = new NotificationJobs(store, recipients, email, transactionManager, false, 1, 2, 1, 2, 90);
        assertThat(boundedWorker.runOutboxBatch()).isOne();
        assertThat(count("notifications")).isEqualTo(2);
        assertThat(jdbc.sql("select fanout_after from outbox_events where state='PENDING'")
                .query(UUID.class).single()).isNotNull();
        assertThat(boundedWorker.runOutboxBatch()).isOne();
        assertThat(count("notifications")).isEqualTo(3);

        jdbc.sql("""
                insert into outbox_events(id, kind, schema_version, resource_id, dedup_key, occurred_at, next_attempt_at)
                values (gen_random_uuid(), 'FUTURE_KIND', 1, gen_random_uuid(), 'future-kind', now(), now()),
                       (gen_random_uuid(), 'POST_PUBLISHED', 2, gen_random_uuid(), 'future-version', now(), now())
                """).update();
        assertThat(jobs.runOutboxBatch()).isEqualTo(2);
        assertThat(jdbc.sql("select failure_code from outbox_events where state='FAILED' and attempts=1")
                .query(String.class).list()).containsExactly("unsupported_event", "unsupported_event");
        assertThat(jobs.runOutboxBatch()).isZero();
        assertThat(count("notifications")).isEqualTo(3);
    }

    @Test
    void emailRequiresOptInAndRetriesWithoutDuplicatingTheInAppEffect() throws Exception {
        Actor recipient = actor("subscriber");
        transaction.executeWithoutResult(status -> direct(Kind.PAYMENT_FAILED, recipient, "without-opt-in"));
        jobs.runOutboxBatch();
        assertThat(count("notification_deliveries")).isZero();
        write(patch(PREFERENCES), recipient, Map.of("preferences", java.util.List.of(
                Map.of("kind", "PAYMENT_FAILED", "channel", "EMAIL", "enabled", true)))).andExpect(status().isOk());
        transaction.executeWithoutResult(status -> direct(Kind.PAYMENT_FAILED, recipient, "with-opt-in"));
        jobs.runOutboxBatch();
        assertThat(count("notification_deliveries")).isEqualTo(1);
        assertThat(count("notifications")).isEqualTo(2);
        when(mail.createMimeMessage()).thenAnswer(call -> new MimeMessage(Session.getInstance(new Properties())));
        doThrow(new MailSendException("synthetic SMTP failure")).doNothing().when(mail).send(any(MimeMessage.class));
        jobs.runDeliveryBatch();
        assertThat(jdbc.sql("select state from notification_deliveries").query(String.class).single()).isEqualTo("PENDING");
        assertThat(jobs.runDeliveryBatch()).isZero();
        jdbc.sql("update notification_deliveries set next_attempt_at = now() - interval '1 second'").update();
        jobs.runDeliveryBatch();
        jobs.runDeliveryBatch();
        verify(mail, times(2)).send(any(MimeMessage.class));
        assertThat(jdbc.sql("select state from notification_deliveries").query(String.class).single()).isEqualTo("SENT");
        assertThat(count("notifications")).isEqualTo(2);
    }

    private void direct(Kind kind, Actor recipient, String key) {
        outbox.append(kind, recipient.id(), null, null, recipient.id(), key, Instant.now());
    }

    private Actor actor(String label) {
        UUID id = UUID.randomUUID();
        UUID session = UUID.randomUUID();
        Instant now = Instant.now();
        jdbc.sql("insert into users(id,email,username,password_hash,status) values (?,?,?,'{test}fixture-digest-unused','ACTIVE')")
                .params(id, label + "@example.test", label).update();
        jdbc.sql("insert into user_roles(user_id,role_id) select ?,id from roles where name='USER'").param(id).update();
        jdbc.sql("""
                insert into auth_sessions(id,user_id,family_id,created_at,expires_at,last_activity_at) values(?,?,?,?,?,?)
                """).params(session, id, session, now.atOffset(ZoneOffset.UTC), now.plusSeconds(3600).atOffset(ZoneOffset.UTC),
                now.atOffset(ZoneOffset.UTC)).update();
        return new Actor(id, tokens.issue(id, session, Set.of(GlobalRole.USER), now));
    }

    private UUID profile(Actor owner) {
        return jdbc.sql("""
                insert into creator_profiles(user_id,slug,display_name,publication_status,onboarding_rules_version,onboarding_accepted_at,
                    published_at, tagline, about)
                values(?,'notification-studio','Notification studio','PUBLISHED','creator-guidelines-v1',now(),now(),
                    'Studio notifications','A synthetic creator for notification testing.') returning id
                """).param(owner.id()).query(UUID.class).single();
    }

    private UUID publicPost(UUID creator) {
        return jdbc.sql("""
                insert into posts(creator_id,slug,title,teaser,content,status,audience,first_published_at,published_at)
                values(?,'notice-fixture','A public title','A safe teaser',
                    '[{"type":"paragraph","spans":[{"text":"A synthetic body"}]}]'::jsonb,
                    'PUBLISHED','PUBLIC',now(),now()) returning id
                """).param(creator).query(UUID.class).single();
    }

    private long count(String table) {
        return jdbc.sql("select count(*) from " + table).query(Long.class).single();
    }

    private ResultActions read(MockHttpServletRequestBuilder request, Actor actor) throws Exception {
        return mvc.perform(request.header(AUTHORIZATION, "Bearer " + actor.token()));
    }

    private ResultActions write(MockHttpServletRequestBuilder request, Actor actor, Object input) throws Exception {
        var csrf = mvc.perform(get("/api/v1/auth/csrf")).andExpect(status().isOk()).andReturn().getResponse();
        String name = "CH-API-XSRF";
        String cookie = csrf.getHeader(SET_COOKIE).split(";", 2)[0].substring(name.length() + 1);
        request.cookie(new Cookie(name, cookie))
                .header("X-XSRF-TOKEN", json.readTree(csrf.getContentAsByteArray()).path("token").asString());
        if (input != null) request.contentType(APPLICATION_JSON).content(json.writeValueAsString(input));
        return read(request, actor);
    }

    private record Actor(UUID id, String token) {}
}
