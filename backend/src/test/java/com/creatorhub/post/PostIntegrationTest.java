package com.creatorhub.post;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.creatorhub.auth.security.AccessTokens;
import com.creatorhub.billing.entitlement.PaidMembershipEntitlements;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItems;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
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

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Testcontainers
class PostIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-bookworm");
    private static final String CREATORS = "/api/v1/creators";
    private static final String POSTS = CREATORS + "/me/posts";
    private static final String FEED = "/api/v1/feed/following";
    private static final String ENGAGEMENT = "/api/v1/posts";
    private static final String COMMENTS = "/api/v1/comments";
    private static final String BOOKMARKS = "/api/v1/users/me/bookmarks";
    private static final String PRIVATE_BODY = "Distinct body marker for audience authorization";
    private static final String TEASER = "A deliberately public preview of studio notes";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient jdbc;
    @Autowired AccessTokens tokens;
    @MockitoBean PaidMembershipEntitlements entitlements;

    @BeforeEach
    void resetFixtures() {
        jdbc.sql("truncate users cascade").update();
    }

    @Test
    void rejectsCrossCreatorReadsWritesAndMissingCsrf() throws Exception {
        Account owner = creator("owned-posts");
        Account other = creator("foreign-studio");
        Account staff = account("staff-viewer", "ADMIN", "MODERATOR");
        JsonNode draft = create(owner, "Owned draft", "PUBLIC", "");
        String path = ownerPath(draft);
        mvc.perform(get(POSTS)).andExpect(status().isUnauthorized());
        authenticated(get(POSTS), staff).andExpect(status().isForbidden());
        authenticated(post(POSTS).contentType(APPLICATION_JSON).content("{\"title\":\"No CSRF\"}"), owner)
                .andExpect(status().isForbidden());
        authenticated(get(path), other).andExpect(status().isNotFound());
        write(patch(path), other, Map.of("version", version(draft), "title", "Foreign update"))
                .andExpect(status().isNotFound());
        transition(other, draft, "publish").andExpect(status().isNotFound());
        write(delete(path).param("version", Long.toString(version(draft))), other, null)
                .andExpect(status().isNotFound());
        authenticated(get(path), owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Owned draft"));
    }

    @Test
    void keepsDraftPrivateAndRetainsIdentityAcrossLifecycle() throws Exception {
        Account owner = creator("post-lifecycle");
        publishCreator(owner);
        JsonNode initial = read(write(post(POSTS), owner, Map.of("title", "Draft from the Studio"))
                .andExpect(status().isCreated()));
        transition(owner, initial, "publish").andExpect(status().isConflict());
        mvc.perform(get(publicPath(owner, initial))).andExpect(status().isNotFound());
        JsonNode edited = read(write(patch(ownerPath(initial)), owner, Map.of(
                "version", version(initial), "slug", "field-notes", "title", "Field notes",
                "content", paragraph("A public field note"), "tags", List.of("Studio", "Updates")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(initial.path("id").asString())));
        JsonNode published = read(transition(owner, edited, "publish").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PUBLISHED")));
        mvc.perform(get(publicPath(owner, published))).andExpect(status().isOk())
                .andExpect(jsonPath("$.access").value("FULL_ACCESS"))
                .andExpect(jsonPath("$.content[0].spans[0].text").value("A public field note"));
        assertSummaryDoesNotContainBody(mvc.perform(get(timeline(owner))).andExpect(status().isOk()));
        write(patch(ownerPath(published)), owner, Map.of("version", version(published), "slug", "changed"))
                .andExpect(status().isConflict());
        JsonNode withdrawn = read(transition(owner, published, "unpublish").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UNPUBLISHED")));
        mvc.perform(get(publicPath(owner, withdrawn))).andExpect(status().isNotFound());
        write(delete(ownerPath(withdrawn)).param("version", Long.toString(version(withdrawn))), owner, null)
                .andExpect(status().isConflict());
        JsonNode republished = read(transition(owner, withdrawn, "publish").andExpect(status().isOk()));
        assertThat(republished.path("firstPublishedAt").asString()).isEqualTo(published.path("firstPublishedAt").asString());
        assertThat(Instant.parse(republished.path("publishedAt").asString()))
                .isAfterOrEqualTo(Instant.parse(published.path("publishedAt").asString()));
        JsonNode archived = read(transition(owner, republished, "archive").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ARCHIVED")));
        transition(owner, archived, "publish").andExpect(status().isConflict());
        write(patch(ownerPath(archived)), owner, Map.of("version", version(archived), "title", "No edit"))
                .andExpect(status().isConflict());
        mvc.perform(get(publicPath(owner, archived))).andExpect(status().isNotFound());
    }

    @Test
    void platformRestrictionsComposeWithPublicReadsAndCreatorPublication() throws Exception {
        Account owner = creator("platform-owner");
        Account viewer = account("platform-reader");
        publishCreator(owner);
        JsonNode published = publish(owner, create(owner, "Restricted article", "PUBLIC", TEASER));
        UUID id = UUID.fromString(published.path("id").asString());
        write(put(CREATORS + "/" + owner.slug() + "/follow"), viewer, null).andExpect(status().isNoContent());
        write(put(ENGAGEMENT + "/" + id + "/bookmark"), viewer, null).andExpect(status().isNoContent());
        jdbc.sql("update posts set platform_hidden_at = clock_timestamp() where id = :id").param("id", id).update();
        mvc.perform(get(publicPath(owner, published))).andExpect(status().isNotFound());
        mvc.perform(get(timeline(owner))).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        authenticated(get(FEED), viewer).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        authenticated(get(BOOKMARKS), viewer).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].post").doesNotExist());
        JsonNode withdrawn = read(transition(owner, published, "unpublish").andExpect(status().isOk()));
        jdbc.sql("update posts set platform_hidden_at = null where id = :id").param("id", id).update();
        mvc.perform(get(publicPath(owner, withdrawn))).andExpect(status().isNotFound());
        transition(owner, withdrawn, "publish").andExpect(status().isOk());
        mvc.perform(get(publicPath(owner, published))).andExpect(status().isOk());
        jdbc.sql("update creator_profiles set platform_hidden_at = clock_timestamp() where user_id = :id")
                .param("id", owner.id()).update();
        mvc.perform(get(CREATORS).param("sort", "followers")).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get(publicPath(owner, published))).andExpect(status().isNotFound());
        authenticated(get(FEED), viewer).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void actualFollowUnlocksOnlyFollowerPostsAndUnfollowConcealsAgain() throws Exception {
        Account owner = creator("follow-spotlight");
        Account viewer = account("follow-reader");
        publishCreator(owner);
        JsonNode followers = publish(owner, create(owner, "Follower note", "FOLLOWERS_ONLY", TEASER));
        JsonNode members = publish(owner, create(owner, "Member note", "MEMBERS_ONLY", "A different teaser"));
        String followerDiscussion = commentsPath(followers);
        write(post(followerDiscussion), owner, Map.of("id", UUID.randomUUID(), "body", "A follower-only comment"))
                .andExpect(status().isCreated());
        authenticated(get(followerDiscussion), viewer).andExpect(status().isNotFound());
        mvc.perform(get(FEED)).andExpect(status().isUnauthorized());
        authenticated(get(FEED), viewer).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        String followerURL = publicPath(owner, followers);
        assertLocked(mvc.perform(get(followerURL)), TEASER);
        assertLocked(authenticated(get(followerURL), viewer), TEASER);
        write(put(CREATORS + "/" + owner.slug() + "/follow"), viewer, null).andExpect(status().isNoContent());
        authenticated(get(followerDiscussion), viewer).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].body").value("A follower-only comment"));
        authenticated(get(followerURL), viewer).andExpect(status().isOk())
                .andExpect(jsonPath("$.access").value("FULL_ACCESS"))
                .andExpect(jsonPath("$.following").value(true))
                .andExpect(jsonPath("$.content[0].spans[0].text").value(PRIVATE_BODY));
        assertLocked(authenticated(get(publicPath(owner, members)), viewer), "A different teaser");
        ResultActions feed = authenticated(get(FEED), viewer).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2));
        assertSummaryDoesNotContainBody(feed);
        write(delete(CREATORS + "/" + owner.slug() + "/follow"), viewer, null).andExpect(status().isNoContent());
        authenticated(get(followerDiscussion), viewer).andExpect(status().isNotFound());
        assertLocked(authenticated(get(followerURL), viewer), TEASER);
        authenticated(get(FEED), viewer).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void staffAndOtherCreatorsCannotReadPaidBodiesAndOwnerCanPreview() throws Exception {
        Account owner = creator("paid-studio");
        Account other = creator("other-producer");
        Account staff = account("paid-app-admin", "ADMIN", "MODERATOR");
        JsonNode draft = create(owner, "Paid draft", "MEMBERS_ONLY", TEASER);
        authenticated(get(ownerPath(draft)), owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].spans[0].text").value(PRIVATE_BODY));
        publishCreator(owner);
        JsonNode published = publish(owner, draft);
        String path = publicPath(owner, published);
        write(post(commentsPath(published)), owner, Map.of("id", UUID.randomUUID(), "body", "Staff cannot view this paid discussion"))
                .andExpect(status().isCreated());
        authenticated(get(commentsPath(published)), staff).andExpect(status().isNotFound());
        assertLocked(authenticated(get(path), staff), TEASER);
        assertLocked(authenticated(get(path), other), TEASER);
        assertLocked(mvc.perform(get(path)), TEASER);
        authenticated(get(path), owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.access").value("FULL_ACCESS"));
    }

    @Test
    void activeTierSelectionIsCreatorScopedAndArchiveDoesNotBroadenAccess() throws Exception {
        Account owner = creator("selected-studio");
        Account other = creator("separate-tiers");
        Account viewer = account("tier-reader");
        UUID ownedTier = publishedTier(owner, "Supporter");
        UUID foreignTier = publishedTier(other, "Foreign");
        String title = "Selected tier post";
        Map<String, Object> initial = Map.of("title", title, "content", paragraph(PRIVATE_BODY),
                "audience", "SELECTED_TIERS", "teaser", TEASER);
        JsonNode draft = read(write(post(POSTS), owner, withTier(initial, ownedTier)).andExpect(status().isCreated()));
        write(post(POSTS), owner, withTier(initial, foreignTier)).andExpect(status().isConflict());
        write(post(POSTS), owner, withTier(initial, UUID.randomUUID())).andExpect(status().isConflict());
        write(post(POSTS), owner, Map.of("title", title, "audience", "SELECTED_TIERS", "tierIds", List.of(ownedTier, ownedTier)))
                .andExpect(status().isBadRequest());
        UUID creatorId = jdbc.sql("select id from creator_profiles where user_id = ?").param(owner.id()).query(UUID.class).single();
        assertThatThrownBy(() -> jdbc.sql("insert into post_tiers(post_id, creator_id, tier_id) values (?, ?, ?)")
                .params(UUID.fromString(draft.path("id").asString()), creatorId, foreignTier).update())
                .isInstanceOf(DataIntegrityViolationException.class);
        publishCreator(owner);
        JsonNode published = publish(owner, draft);
        assertLocked(authenticated(get(publicPath(owner, published)), viewer), TEASER);
        write(post(CREATORS + "/me/tiers/" + ownedTier + "/archive"), owner, null).andExpect(status().isOk());
        authenticated(get(ownerPath(published)), owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.tierIds[0]").value(ownedTier.toString()));
        assertLocked(authenticated(get(publicPath(owner, published)), viewer), TEASER);
        JsonNode withdrawn = read(transition(owner, published, "unpublish").andExpect(status().isOk()));
        transition(owner, withdrawn, "publish").andExpect(status().isConflict());
    }

    @Test
    void appliesOneBatchedCreatorAndTierDecisionAcrossPostReadsWithoutLeakingBodies() throws Exception {
        Account owner = creator("premium-studio");
        Account other = creator("foreign-studio");
        Account subscriber = account("paid-reader");
        Account follower = account("free-reader");
        UUID ownerId = jdbc.sql("select id from creator_profiles where user_id = ?").param(owner.id()).query(UUID.class).single();
        UUID otherId = jdbc.sql("select id from creator_profiles where user_id = ?").param(other.id()).query(UUID.class).single();
        UUID memberTier = publishedTier(owner, "Reading room");
        UUID wrongTier = publishedTier(owner, "Collectors");
        publishCreator(owner);
        publishCreator(other);
        JsonNode members = publish(owner, create(owner, "Member archive", "MEMBERS_ONLY", TEASER));
        JsonNode foreign = publish(other, create(other, "Foreign archive", "MEMBERS_ONLY", TEASER));
        JsonNode followerPost = publish(owner, create(owner, "Follower archive", "FOLLOWERS_ONLY", TEASER));
        Map<String, Object> input = Map.of("title", "Tier archive", "audience", "SELECTED_TIERS", "teaser", TEASER,
                "content", paragraph(PRIVATE_BODY));
        JsonNode selected = publish(owner, read(write(post(POSTS), owner, withTier(input, memberTier)).andExpect(status().isCreated())));
        when(entitlements.qualifyingTiers(eq(subscriber.id()), any(), any())).thenAnswer(call -> {
            var creators = call.<List<UUID>>getArgument(1);
            return creators.contains(ownerId) ? Map.of(ownerId, Set.of(memberTier)) : Map.of();
        });
        when(entitlements.qualifyingTiers(eq(follower.id()), any(), any())).thenReturn(Map.of(ownerId, Set.of(wrongTier)));

        authenticated(get(publicPath(owner, members)), subscriber).andExpect(status().isOk())
                .andExpect(header().string(CACHE_CONTROL, containsString("no-store")))
                .andExpect(jsonPath("$.access").value("FULL_ACCESS"))
                .andExpect(jsonPath("$.following").value(false))
                .andExpect(jsonPath("$.content[0].spans[0].text").value(PRIVATE_BODY));
        authenticated(get(publicPath(owner, selected)), subscriber).andExpect(status().isOk())
                .andExpect(jsonPath("$.access").value("FULL_ACCESS"))
                .andExpect(jsonPath("$.requiredTiers[0].id").value(memberTier.toString()))
                .andExpect(jsonPath("$.requiredTiers[0].name").value("Reading room"));
        assertLocked(authenticated(get(publicPath(owner, selected)), follower), TEASER);
        assertLocked(authenticated(get(publicPath(other, foreign)), subscriber), TEASER);
        assertLocked(authenticated(get(publicPath(owner, followerPost)), subscriber), TEASER);
        assertLocked(mvc.perform(get(publicPath(owner, members))), TEASER);

        authenticated(get(FEED), subscriber).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        write(put(CREATORS + "/" + owner.slug() + "/follow"), subscriber, null).andExpect(status().isNoContent());
        write(put(CREATORS + "/" + other.slug() + "/follow"), subscriber, null).andExpect(status().isNoContent());
        clearInvocations(entitlements);
        ResultActions feed = authenticated(get(FEED), subscriber).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].access", hasItems("FULL_ACCESS", "LOCKED")));
        assertSummaryDoesNotContainBody(feed);
        verify(entitlements).qualifyingTiers(eq(subscriber.id()), org.mockito.ArgumentMatchers.argThat(
                ids -> ids.size() == 2 && ids.containsAll(Set.of(ownerId, otherId))), any());
        verifyNoMoreInteractions(entitlements);

        write(post(CREATORS + "/me/tiers/" + memberTier + "/archive"), owner, null).andExpect(status().isOk());
        authenticated(get(publicPath(owner, selected)), subscriber).andExpect(status().isOk())
                .andExpect(jsonPath("$.access").value("FULL_ACCESS"))
                .andExpect(jsonPath("$.requiredTiers").isEmpty());
        assertLocked(authenticated(get(publicPath(owner, selected)), follower), TEASER);
        transition(owner, selected, "unpublish").andExpect(status().isOk());
        authenticated(get(publicPath(owner, selected)), subscriber).andExpect(status().isNotFound());
    }

    @ParameterizedTest
    @ValueSource(strings = {"javascript:alert(1)", "data:text/html,test", "file:///test", "//unsafe.example.test",
            "https://username@unsafe.example.test/"})
    void rejectsDangerousLinkSchemesAndUserInfo(String url) throws Exception {
        Account owner = creator("link-validation");
        var link = Map.of("text", "external source", "href", url);
        write(post(POSTS), owner, Map.of("title", "Unsafe link", "content", List.of(Map.of(
                "type", "paragraph", "spans", List.of(link))))).andExpect(status().isBadRequest());
        assertThat(jdbc.sql("select count(*) from posts").query(Long.class).single()).isZero();
    }

    @Test
    void documentsCanonicalSupportedBlocksAndRejectsArbitraryStructure() throws Exception {
        Account owner = creator("rich-format");
        List<Map<String, Object>> document = List.of(
                Map.of("type", "heading", "level", 2, "spans", List.of(Map.of("text", "Field log"))),
                Map.of("type", "quote", "spans", List.of(Map.of("text", "An italic quote", "italic", true))),
                Map.of("type", "orderedList", "items", List.of(List.of(Map.of("text", "First item", "bold", true)))),
                Map.of("type", "unorderedList", "items", List.of(List.of(Map.of("text", "Safe source",
                        "href", "https://example.test/notes")))),
                Map.of("type", "codeBlock", "text", "<script>literal code</script>"));
        JsonNode drafted = read(write(post(POSTS), owner, Map.of("title", "Formatting", "content", document))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.content.length()").value(5)));
        write(patch(ownerPath(drafted)), owner, Map.of("version", version(drafted), "content",
                List.of(Map.of("type", "html", "text", "<script>unsupported</script>"))))
                .andExpect(status().isBadRequest());
        write(patch(ownerPath(drafted)), owner, Map.of("version", version(drafted), "content",
                List.of(Map.of("type", "paragraph", "spans", List.of(Map.of("text", "arbitrary",
                        "onClick", "unsupported")))))).andExpect(status().isBadRequest());
        write(patch(ownerPath(drafted)), owner, Map.of("version", version(drafted), "status", "PUBLISHED"))
                .andExpect(status().isBadRequest());
        write(patch(ownerPath(drafted)), owner, Map.of("version", version(drafted), "teaser", "x".repeat(150_000)))
                .andExpect(status().isPayloadTooLarge());
        authenticated(get(ownerPath(drafted)), owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.content[4].text").value("<script>literal code</script>"));
    }

    @Test
    void filtersBeforePaginationAndConcealsRestrictedCreatorsAndTheirTags() throws Exception {
        Account owner = creator("timeline-studio");
        Account viewer = account("timeline-reader");
        publishCreator(owner);
        JsonNode first = taggedPost(owner, "First studio note", "studio");
        JsonNode second = taggedPost(owner, "Second studio note", "studio");
        create(owner, "Draft marker", "PUBLIC", "");
        write(put(CREATORS + "/" + owner.slug() + "/follow"), viewer, null).andExpect(status().isNoContent());
        mvc.perform(get(timeline(owner)).param("tag", "studio").param("page", "0").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].id").value(second.path("id").asString()));
        mvc.perform(get(timeline(owner)).param("tag", "studio").param("page", "1").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].id").value(first.path("id").asString()));
        mvc.perform(get(timeline(owner)).param("tag", "missing")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
        jdbc.sql("update users set status = 'SUSPENDED', suspended_until = now() + interval '1 day' where id = ?")
                .param(owner.id()).update();
        authenticated(get(POSTS), owner).andExpect(status().isUnauthorized());
        mvc.perform(get(timeline(owner))).andExpect(status().isNotFound());
        mvc.perform(get(publicPath(owner, second))).andExpect(status().isNotFound());
        authenticated(get(FEED), viewer).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void serializesCompetingEditsAndGeneratedSlugs() throws Exception {
        Account owner = creator("race-studio");
        var firstDraft = Map.of("title", "Shared slug title", "content", paragraph("Some content"));
        assertThat(race(() -> write(post(POSTS), owner, firstDraft), () -> write(post(POSTS), owner, firstDraft)))
                .containsExactlyInAnyOrder(201, 201);
        assertThat(jdbc.sql("select count(distinct slug) from posts").query(Long.class).single()).isEqualTo(2);
        JsonNode draft = create(owner, "Race draft", "PUBLIC", "");
        assertThat(race(() -> write(patch(ownerPath(draft)), owner,
                        Map.of("version", version(draft), "title", "One change")),
                () -> write(patch(ownerPath(draft)), owner, Map.of("version", version(draft), "title", "Other change"))))
                .containsExactlyInAnyOrder(200, 409);
        JsonNode latest = read(authenticated(get(ownerPath(draft)), owner).andExpect(status().isOk()));
        assertThat(version(latest)).isEqualTo(version(draft) + 1);
        assertThat(race(() -> transition(owner, latest, "publish"), () -> write(patch(ownerPath(latest)), owner,
                Map.of("version", version(latest), "title", "Race a publication"))))
                .containsExactlyInAnyOrder(200, 409);
    }

    @Test
    void deletesOnlyOwnedNeverPublishedDraftAndAllowsSameSlugInOtherStudio() throws Exception {
        Account owner = creator("first-slug-owner");
        Account other = creator("second-slug-owner");
        Map<String, Object> payload = Map.of("title", "Same URL segment", "slug", "reusable-slug", "tags", List.of("notes"));
        JsonNode first = read(write(post(POSTS), owner, payload).andExpect(status().isCreated()));
        write(post(POSTS), owner, payload).andExpect(status().isConflict());
        write(post(POSTS), other, payload).andExpect(status().isCreated());
        write(delete(ownerPath(first)).param("version", Long.toString(version(first))), owner, null)
                .andExpect(status().isNoContent());
        authenticated(get(ownerPath(first)), owner).andExpect(status().isNotFound());
        assertThat(jdbc.sql("select count(*) from post_tags").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void commentsArePlainTextIdempotentAndAuthorControlled() throws Exception {
        Account owner = creator("discussion-author");
        Account author = account("private-commenter");
        Account other = account("another-commenter", "ADMIN");
        publishCreator(owner);
        JsonNode published = publish(owner, create(owner, "Public discussion", "PUBLIC", ""));
        String path = commentsPath(published);
        UUID comment = UUID.randomUUID();
        String literal = "<script>alert(1)</script> Zażółć 😀";

        mvc.perform(post(path).contentType(APPLICATION_JSON).content(json.writeValueAsString(
                Map.of("id", comment, "body", literal)))).andExpect(status().isForbidden());
        authenticated(post(path).contentType(APPLICATION_JSON).content(json.writeValueAsString(
                Map.of("id", comment, "body", literal))), author).andExpect(status().isForbidden());
        write(post(path), author, Map.of("id", comment, "body", " \r\n")).andExpect(status().isBadRequest());
        write(post(path), author, Map.of("id", comment, "body", "a".repeat(2001))).andExpect(status().isBadRequest());
        var saved = read(write(post(path), author, Map.of("id", comment, "body", "  " + literal + "  "))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.body").value(literal)));
        write(post(path), author, Map.of("id", comment, "body", literal))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.id").value(comment.toString()));
        write(post(path), other, Map.of("id", comment, "body", literal)).andExpect(status().isConflict());
        mvc.perform(get(path)).andExpect(status().isOk())
                .andExpect(header().string(CACHE_CONTROL, containsString("no-store")))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].body").value(literal))
                .andExpect(jsonPath("$.items[0].author.displayName").value("Community member"))
                .andExpect(jsonPath("$.items[0].author.avatarUrl").doesNotExist())
                .andExpect(jsonPath("$.items[0].author.email").doesNotExist());
        write(patch(COMMENTS + "/" + comment), other, Map.of("body", "Staff rewrite", "version", version(saved)))
                .andExpect(status().isNotFound());
        var updated = read(write(patch(COMMENTS + "/" + comment), author,
                Map.of("body", "Edited fixture", "version", version(saved))).andExpect(status().isOk())
                .andExpect(jsonPath("$.editedAt").exists()));
        assertThat(updated.path("createdAt").asString()).isEqualTo(saved.path("createdAt").asString());
        write(patch(COMMENTS + "/" + comment), author, Map.of("body", "Stale edit", "version", version(saved)))
                .andExpect(status().isConflict());
    }

    @Test
    void boundedRepliesHideAndRestoreAsOneThreadAndSurviveAuthorDeletion() throws Exception {
        Account owner = creator("discussion-owner");
        Account otherOwner = creator("unrelated-moderator");
        Account author = account("thread-author");
        Account reader = account("thread-reader");
        publishCreator(owner);
        var article = publish(owner, create(owner, "Threaded discussion", "PUBLIC", ""));
        var second = publish(owner, create(owner, "A different post", "PUBLIC", ""));
        String path = commentsPath(article);
        UUID root = UUID.randomUUID(), reply = UUID.randomUUID();
        write(post(path), author, Map.of("id", root, "body", "Original root")).andExpect(status().isCreated());
        write(post(path), reader, Map.of("id", reply, "body", "Visible reply", "parentId", root)).andExpect(status().isCreated());
        write(post(path), reader, Map.of("id", UUID.randomUUID(), "body", "Too deep", "parentId", reply))
                .andExpect(status().isNotFound());
        write(post(commentsPath(second)), reader, Map.of("id", UUID.randomUUID(), "body", "Wrong post", "parentId", root))
                .andExpect(status().isNotFound());
        var invalidReply = jdbc.sql("""
                insert into comments (id, post_id, author_id, parent_id, body, created_at)
                values (?, ?, ?, ?, 'Invalid direct reply', now())
                """);
        assertThatThrownBy(() -> invalidReply.params(UUID.randomUUID(), UUID.fromString(second.path("id").asString()),
                reader.id(), root).update()).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_comments_parent_root");
        assertThatThrownBy(() -> jdbc.sql("""
                insert into comments (id, post_id, author_id, parent_id, body, created_at)
                values (?, ?, ?, ?, 'Invalid depth', now())
                """).params(UUID.randomUUID(), UUID.fromString(article.path("id").asString()), reader.id(), reply).update())
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("fk_comments_parent_root");
        String replies = path + "/" + root + "/replies";
        mvc.perform(get(replies).param("size", "1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(reply.toString()));
        String moderation = ownerPath(article) + "/comments/" + root;
        write(post(moderation + "/hide"), otherOwner, null).andExpect(status().isNotFound());
        write(post(moderation + "/hide"), owner, null).andExpect(status().isNoContent());
        mvc.perform(get(path)).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(get(replies)).andExpect(status().isNotFound());
        write(put(COMMENTS + "/" + reply + "/like"), author, null).andExpect(status().isNotFound());
        write(post(moderation + "/restore"), owner, null).andExpect(status().isNoContent());
        mvc.perform(get(path)).andExpect(status().isOk()).andExpect(jsonPath("$.items[0].replyCount").value(1));
        write(delete(COMMENTS + "/" + root), author, null).andExpect(status().isNoContent());
        write(delete(COMMENTS + "/" + root), author, null).andExpect(status().isNoContent());
        mvc.perform(get(path)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].status").value("DELETED"))
                .andExpect(jsonPath("$.items[0].body").doesNotExist());
        mvc.perform(get(replies)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].body").value("Visible reply"));
        assertThat(write(post(moderation + "/restore"), owner, null).andReturn().getResponse().getStatus())
                .isIn(404, 409);

        UUID hiddenRoot = UUID.randomUUID();
        write(post(path), author, Map.of("id", hiddenRoot, "body", "A later hidden root")).andExpect(status().isCreated());
        write(post(path), reader, Map.of("id", UUID.randomUUID(), "parentId", hiddenRoot, "body", "Reply to hide with root"))
                .andExpect(status().isCreated());
        String hiddenModeration = ownerPath(article) + "/comments/" + hiddenRoot;
        write(post(hiddenModeration + "/hide"), owner, null).andExpect(status().isNoContent());
        write(delete(COMMENTS + "/" + hiddenRoot), author, null).andExpect(status().isNoContent());
        mvc.perform(get(path + "/" + hiddenRoot + "/replies")).andExpect(status().isNotFound());
        write(post(hiddenModeration + "/restore"), owner, null).andExpect(status().isNotFound());
    }

    @Test
    void reactionsAndPinsConvergeUnderConcurrentRequests() throws Exception {
        Account owner = creator("pin-owner");
        Account viewer = account("pin-reader");
        publishCreator(owner);
        var article = publish(owner, create(owner, "Pin discussion", "PUBLIC", ""));
        String path = commentsPath(article);
        String postId = article.path("id").asString();
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        var firstRequest = Map.of("id", first, "body", "First root");
        assertThat(race(() -> write(post(path), viewer, firstRequest), () -> write(post(path), viewer, firstRequest)))
                .containsExactly(201, 201);
        write(post(path), viewer, Map.of("id", second, "body", "Second root")).andExpect(status().isCreated());
        mvc.perform(get(path).param("sort", "OLDEST").param("size", "1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(first.toString()));
        mvc.perform(get(path).param("sort", "NEWEST").param("size", "1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(second.toString()));
        mvc.perform(get(path).param("size", "500")).andExpect(status().isBadRequest());
        mvc.perform(get(path).param("sort", "unrecognized")).andExpect(status().isBadRequest());
        String pin = ownerPath(article) + "/pinned-comment";
        assertThat(race(() -> write(put(pin), owner, Map.of("commentId", first)),
                () -> write(put(pin), owner, Map.of("commentId", second)))).containsExactly(204, 204);
        var firstPage = read(mvc.perform(get(path).param("page", "0").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.pinned.pinned").value(true)));
        assertThat(firstPage.path("items").get(0).path("id").asString()).isNotEqualTo(firstPage.path("pinned").path("id").asString());
        mvc.perform(get(path).param("page", "1").param("size", "1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.pinned").doesNotExist()).andExpect(jsonPath("$.items").isEmpty());
        UUID winner = UUID.fromString(firstPage.path("pinned").path("id").asString());
        write(post(ownerPath(article) + "/comments/" + winner + "/hide"), owner, null).andExpect(status().isNoContent());
        mvc.perform(get(path)).andExpect(status().isOk()).andExpect(jsonPath("$.pinned").doesNotExist());

        String like = ENGAGEMENT + "/" + postId + "/like";
        assertThat(race(() -> write(put(like), viewer, null), () -> write(put(like), viewer, null))).containsExactly(204, 204);
        assertThat(jdbc.sql("select count(*) from post_likes where post_id = ?").param(UUID.fromString(postId))
                .query(Long.class).single()).isEqualTo(1);
        authenticated(get(ENGAGEMENT + "/engagement").param("postId", postId), viewer).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].likeCount").value(1)).andExpect(jsonPath("$[0].liked").value(true));
        write(delete(like), viewer, null).andExpect(status().isNoContent());
        write(delete(like), viewer, null).andExpect(status().isNoContent());
        String commentLike = COMMENTS + "/" + (winner.equals(first) ? second : first) + "/like";
        assertThat(race(() -> write(put(commentLike), viewer, null), () -> write(put(commentLike), viewer, null)))
                .containsExactly(204, 204);
        mvc.perform(get(path).param("sort", "MOST_LIKED")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].likeCount").value(1));
        write(delete(commentLike), viewer, null).andExpect(status().isNoContent());
    }

    @Test
    void privateBookmarksKeepLockedTeasersAndRedactWithdrawnPosts() throws Exception {
        Account owner = creator("saved-studio");
        Account viewer = account("saved-reader");
        Account stranger = account("saved-stranger");
        publishCreator(owner);
        var paid = publish(owner, create(owner, "Member journal", "MEMBERS_ONLY", TEASER));
        var draft = create(owner, "Private draft", "PUBLIC", "");
        String paidId = paid.path("id").asString();
        String bookmark = ENGAGEMENT + "/" + paidId + "/bookmark";
        write(put(ENGAGEMENT + "/" + draft.path("id").asString() + "/bookmark"), viewer, null)
                .andExpect(status().isNotFound());
        assertThat(race(() -> write(put(bookmark), viewer, null), () -> write(put(bookmark), viewer, null)))
                .containsExactly(204, 204);
        authenticated(get(BOOKMARKS), stranger).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        authenticated(get(BOOKMARKS).param("size", "1"), viewer).andExpect(status().isOk())
                .andExpect(header().string(CACHE_CONTROL, containsString("no-store")))
                .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].post.fullAccess").value(false))
                .andExpect(jsonPath("$.items[0].post.teaser").value(TEASER))
                .andExpect(jsonPath("$.items[0].post.content").doesNotExist());
        authenticated(get(ENGAGEMENT + "/engagement").param("postId", paidId), viewer).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].bookmarked").value(true)).andExpect(jsonPath("$[0].commentCount").doesNotExist())
                .andExpect(jsonPath("$[0].likeCount").doesNotExist());
        authenticated(get(commentsPath(paid)), viewer).andExpect(status().isNotFound());
        write(put(ENGAGEMENT + "/" + paidId + "/like"), viewer, null).andExpect(status().isNotFound());
        transition(owner, paid, "unpublish").andExpect(status().isOk());
        authenticated(get(BOOKMARKS), viewer).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].postId").value(paidId)).andExpect(jsonPath("$.items[0].post").doesNotExist());
        write(delete(bookmark), viewer, null).andExpect(status().isNoContent());
        authenticated(get(BOOKMARKS), viewer).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void engagementRechecksAudienceCreatorSubscriberAndSessionAfterInteraction() throws Exception {
        Account owner = creator("access-studio");
        Account viewer = account("access-reader");
        publishCreator(owner);
        var article = publish(owner, create(owner, "Audience changes", "PUBLIC", TEASER));
        String postId = article.path("id").asString();
        String discussion = commentsPath(article);
        String like = ENGAGEMENT + "/" + postId + "/like";
        String bookmark = ENGAGEMENT + "/" + postId + "/bookmark";
        UUID comment = UUID.randomUUID();
        write(post(discussion), viewer, Map.of("id", comment, "body", "A historical comment"))
                .andExpect(status().isCreated());
        write(put(like), viewer, null).andExpect(status().isNoContent());
        write(put(bookmark), viewer, null).andExpect(status().isNoContent());

        var followerOnly = read(write(patch(ownerPath(article)), owner,
                Map.of("version", version(article), "audience", "FOLLOWERS_ONLY")).andExpect(status().isOk()));
        authenticated(get(discussion), viewer).andExpect(status().isNotFound());
        write(put(like), viewer, null).andExpect(status().isNotFound());
        authenticated(get(BOOKMARKS), viewer).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].post.fullAccess").value(false));

        write(patch(ownerPath(followerOnly)), owner,
                Map.of("version", version(followerOnly), "audience", "PUBLIC")).andExpect(status().isOk());
        authenticated(get(discussion), viewer).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(comment.toString()));
        jdbc.sql("update users set status = 'SUSPENDED', suspended_until = now() + interval '1 day' where id = ?")
                .param(owner.id()).update();
        authenticated(get(discussion), viewer).andExpect(status().isNotFound());
        authenticated(get(BOOKMARKS), viewer).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].post").doesNotExist());
        jdbc.sql("update users set status = 'ACTIVE', suspended_until = null where id = ?").param(owner.id()).update();

        jdbc.sql("update users set status = 'SUSPENDED', suspended_until = now() + interval '1 day' where id = ?")
                .param(viewer.id()).update();
        authenticated(get(discussion), viewer).andExpect(status().isUnauthorized());
        write(put(like), viewer, null).andExpect(status().isUnauthorized());
        jdbc.sql("update users set status = 'ACTIVE', suspended_until = null where id = ?").param(viewer.id()).update();
        jdbc.sql("update auth_sessions set revoked_at = now() where user_id = ?").param(viewer.id()).update();
        authenticated(get(discussion), viewer).andExpect(status().isUnauthorized());
        authenticated(get(BOOKMARKS), viewer).andExpect(status().isUnauthorized());
        assertThat(jdbc.sql("select count(*) from post_likes where post_id = ? and user_id = ?")
                .params(UUID.fromString(postId), viewer.id()).query(Long.class).single()).isEqualTo(1);
    }

    private static String commentsPath(JsonNode post) {
        return ENGAGEMENT + "/" + post.path("id").asString() + "/comments";
    }

    private JsonNode taggedPost(Account owner, String title, String tag) throws Exception {
        return publish(owner, read(write(post(POSTS), owner, Map.of("title", title, "tags", List.of(tag),
                "content", paragraph(PRIVATE_BODY))).andExpect(status().isCreated())));
    }

    private UUID publishedTier(Account owner, String name) throws Exception {
        JsonNode tier = read(write(post(CREATORS + "/me/tiers"), owner, Map.of("name", name, "description", "A support tier"))
                .andExpect(status().isCreated()));
        String tierPath = CREATORS + "/me/tiers/" + tier.path("id").asString();
        write(put(tierPath + "/prices/monthly"), owner, json.readTree("""
                {"currency":"USD","amountMinor":1200,"expectedCurrentPriceId":null}
                """)).andExpect(status().isOk());
        write(post(tierPath + "/publish"), owner, null).andExpect(status().isOk());
        return UUID.fromString(tier.path("id").asString());
    }

    private void assertLocked(ResultActions result, String teaser) throws Exception {
        JsonNode locked = read(result.andExpect(status().isOk())
                .andExpect(header().string(CACHE_CONTROL, containsString("no-store")))
                .andExpect(jsonPath("$.access").value("LOCKED")).andExpect(jsonPath("$.teaser").value(teaser)));
        assertThat(locked.has("content")).isFalse();
        assertThat(locked.has("attachments")).isFalse();
        assertThat(locked.toString()).doesNotContain(PRIVATE_BODY, "password", "example.test");
    }

    private void assertSummaryDoesNotContainBody(ResultActions result) {
        var items = read(result).path("items");
        assertThat(items.isArray()).isTrue();
        assertThat(items).isNotEmpty().allSatisfy(item -> assertThat(item.has("content")).isFalse());
        assertThat(items.toString()).doesNotContain(PRIVATE_BODY);
    }

    private JsonNode create(Account owner, String title, String audience, String teaser) throws Exception {
        return read(write(post(POSTS), owner, Map.of("title", title, "audience", audience, "teaser", teaser,
                "content", paragraph(PRIVATE_BODY))).andExpect(status().isCreated()));
    }

    private static Map<String, Object> withTier(Map<String, Object> base, UUID tierId) {
        var post = new java.util.HashMap<>(base);
        post.put("tierIds", List.of(tierId));
        return post;
    }

    private JsonNode publish(Account owner, JsonNode draft) throws Exception {
        return read(transition(owner, draft, "publish").andExpect(status().isOk()));
    }

    private ResultActions transition(Account owner, JsonNode post, String action) throws Exception {
        return write(post(ownerPath(post) + "/" + action).param("version", Long.toString(version(post))), owner, null);
    }

    private void publishCreator(Account owner) throws Exception {
        write(post(CREATORS + "/me/publish"), owner, null).andExpect(status().isOk());
    }

    private static List<Map<String, Object>> paragraph(String text) {
        return List.of(Map.of("type", "paragraph", "spans", List.of(Map.of("text", text))));
    }

    private static long version(JsonNode post) {
        assertThat(post.path("version").isIntegralNumber()).isTrue();
        return post.path("version").longValue();
    }

    private static String ownerPath(JsonNode post) {
        return POSTS + "/" + post.path("id").asString();
    }

    private static String timeline(Account owner) {
        return CREATORS + "/" + owner.slug() + "/posts";
    }

    private static String publicPath(Account owner, JsonNode post) {
        return timeline(owner) + "/" + post.path("slug").asString();
    }

    private ResultActions write(MockHttpServletRequestBuilder request, Account account, Object input) throws Exception {
        var csrf = mvc.perform(get("/api/v1/auth/csrf")).andExpect(status().isOk()).andReturn().getResponse();
        String name = "CH-API-XSRF";
        String value = csrf.getHeader(SET_COOKIE).split(";", 2)[0].substring(name.length() + 1);
        request.cookie(new Cookie(name, value))
                .header("X-XSRF-TOKEN", json.readTree(csrf.getContentAsByteArray()).path("token").asString());
        if (input != null) {
            request.contentType(APPLICATION_JSON).content(json.writeValueAsString(input));
        }
        return authenticated(request, account);
    }

    private ResultActions authenticated(MockHttpServletRequestBuilder request, Account account) throws Exception {
        return mvc.perform(request.header(AUTHORIZATION, "Bearer " + account.bearer()));
    }

    private JsonNode read(ResultActions result) {
        return json.readTree(result.andReturn().getResponse().getContentAsByteArray());
    }

    private Account creator(String slug) throws Exception {
        Account owner = account(slug);
        write(post(CREATORS + "/onboarding"), owner, Map.of("slug", slug, "displayName", "Public studio",
                "tagline", "Creator community", "about", "Independent creator biography",
                "categorySlugs", List.of("writing"), "acceptRules", true, "rulesVersion", "creator-guidelines-v1"))
                .andExpect(status().isCreated());
        return owner;
    }

    private Account account(String slug, String... extraRoles) {
        UUID id = UUID.randomUUID();
        UUID session = UUID.randomUUID();
        Instant now = Instant.now();
        String username = slug.replace('-', '_');
        jdbc.sql("insert into users(id, email, username, password_hash, status) values(?, ?, ?, ?, 'ACTIVE')")
                .params(id, username + "@example.test", username, "{test}fixture-digest-unused").update();
        jdbc.sql("insert into user_profiles(user_id, display_name, visibility) values(?, 'Personal name', 'PRIVATE')")
                .param(id).update();
        List<String> roles = new ArrayList<>(List.of(extraRoles));
        roles.add("USER");
        for (String role : roles) {
            jdbc.sql("insert into user_roles(user_id, role_id) select ?, id from roles where name = ?")
                    .params(id, role).update();
        }
        jdbc.sql("""
                insert into auth_sessions(id, user_id, family_id, created_at, expires_at, last_activity_at)
                values (:id, :user, :id, :now, :expires, :now)
                """).param("id", session).param("user", id).param("now", now.atOffset(ZoneOffset.UTC))
                .param("expires", now.plusSeconds(3600).atOffset(ZoneOffset.UTC)).update();
        return new Account(id, slug, tokens.issue(id, session, Set.of(GlobalRole.USER), now));
    }

    private List<Integer> race(Action first, Action second) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            List<Future<Integer>> pending = new ArrayList<>();
            for (Action action : List.of(first, second)) {
                pending.add(workers.submit(() -> {
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new AssertionError("Concurrent requests did not start");
                    }
                    return action.run().andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> future : pending) {
                statuses.add(future.get(10, TimeUnit.SECONDS));
            }
            return statuses;
        }
    }

    private record Account(UUID id, String slug, String bearer) {}

    @FunctionalInterface
    private interface Action {
        ResultActions run() throws Exception;
    }
}
