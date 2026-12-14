package com.creatorhub.media;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;

import com.creatorhub.auth.security.AccessTokens;
import com.creatorhub.billing.entitlement.PaidMembershipEntitlements;
import com.creatorhub.medialibrary.LibraryMedia;
import com.creatorhub.shared.exception.ApiProblem;
import com.creatorhub.user.GlobalRole;
import io.minio.MinioClient;
import io.minio.StatObjectArgs;
import io.minio.errors.ErrorResponseException;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.HttpHeaders.CACHE_CONTROL;
import static org.springframework.http.HttpHeaders.CONTENT_DISPOSITION;
import static org.springframework.http.HttpHeaders.CONTENT_RANGE;
import static org.springframework.http.HttpHeaders.IF_NONE_MATCH;
import static org.springframework.http.HttpHeaders.RANGE;
import static org.springframework.http.HttpHeaders.SET_COOKIE;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "creatorhub.library.quota-bytes=4096",
        "creatorhub.library.max-document-bytes=3000"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Testcontainers
class AdvancedMediaIntegrationTest {
    private static final String CREATORS = "/api/v1/creators";
    private static final String LIBRARY = CREATORS + "/me/media";
    private static final String POSTS = CREATORS + "/me/posts";
    private static final String BUCKET = "advanced-media-tests";
    private static final String ACCESS_KEY = UUID.randomUUID().toString().replace("-", "").substring(0, 20);
    private static final String SECRET_KEY = UUID.randomUUID().toString().replace("-", "");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-bookworm");

    @Container
    static final GenericContainer<?> STORAGE = new GenericContainer<>(DockerImageName.parse(
            "chrislusf/seaweedfs:4.56@sha256:01e431db4f26c46be5c9a038e52931e7a067066b4d1fa3cbf08f720481f8466d"))
            .withEnv("AWS_ACCESS_KEY_ID", ACCESS_KEY)
            .withEnv("AWS_SECRET_ACCESS_KEY", SECRET_KEY)
            .withEnv("S3_BUCKET", BUCKET)
            .withExposedPorts(8333)
            .withCreateContainerCmdModifier(command -> command.withEntrypoint("weed"))
            .withCommand("mini", "-dir=/data", "-ip.bind=0.0.0.0", "-admin.ui=false", "-webdav=false",
                    "-s3.autoCreateBucket=false", "-master.telemetry=false")
            .waitingFor(Wait.forHttp("/").forPort(8333).forStatusCode(403).withStartupTimeout(Duration.ofMinutes(1)));

    @DynamicPropertySource
    static void storageProperties(DynamicPropertyRegistry registry) {
        registry.add("creatorhub.media.endpoint", AdvancedMediaIntegrationTest::storageEndpoint);
        registry.add("creatorhub.media.access-key", () -> ACCESS_KEY);
        registry.add("creatorhub.media.secret-key", () -> SECRET_KEY);
        registry.add("creatorhub.media.bucket", () -> BUCKET);
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient jdbc;
    @Autowired AccessTokens accessTokens;
    @Autowired LibraryMedia library;
    @MockitoSpyBean MediaStorage objectStorage;
    @MockitoBean PaidMembershipEntitlements entitlements;

    @Test
    void uploadsAllCategoriesStreamsBytesAndKeepsTheBucketPrivate() throws Exception {
        var owner = creator();
        byte[] image = png(12, 12);
        byte[] audio = wave();
        byte[] video = webm();
        byte[] document = "CreatorHub sample download.\n".getBytes(StandardCharsets.UTF_8);
        JsonNode uploadedImage = upload(owner, "IMAGE", "test-picture.png", "image/png", image);
        JsonNode uploadedAudio = upload(owner, "AUDIO", "sample-track.wav", "audio/wav", audio);
        JsonNode uploadedVideo = upload(owner, "VIDEO", "sample-video.webm", "video/webm", video);
        JsonNode uploadedText = upload(owner, "DOCUMENT", "sample-notes.txt", "text/plain", document);
        assertThat(uploadedImage.path("width").asInt()).isEqualTo(12);
        assertThat(uploadedImage.path("height").asInt()).isEqualTo(12);
        assertThat(uploadedVideo.path("contentType").asString()).isEqualTo("video/webm");
        long storedBytes = List.of(uploadedImage, uploadedAudio, uploadedVideo, uploadedText).stream()
                .mapToLong(asset -> asset.path("sizeBytes").asLong()).sum();
        JsonNode quota = read(authenticated(get(LIBRARY + "/quota"), owner).andExpect(status().isOk()));
        assertThat(quota.path("usedBytes").asLong()).isGreaterThanOrEqualTo(storedBytes);
        assertThat(quota.path("reservedBytes").asLong()).isZero();
        assertThat(quota.path("availableBytes").asLong()).isEqualTo(4096 - quota.path("usedBytes").asLong());
        authenticated(get(LIBRARY).param("category", "VIDEO").param("q", "video"), owner)
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(id(uploadedVideo)));
        assertThat(uploadedAudio.has("storageKey")).isFalse();
        var grant = grant(LIBRARY + "/" + id(uploadedAudio) + "/access", owner);
        mvc.perform(get(grant.url())).andExpect(status().isNotFound());
        delivered(get(grant.url()).cookie(grant.cookie()).header(RANGE, "bytes=44-47"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string(CONTENT_RANGE, "bytes 44-47/" + audio.length))
                .andExpect(header().string(CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().bytes(java.util.Arrays.copyOfRange(audio, 44, 48)));
        delivered(get(grant.url()).cookie(grant.cookie()).header(RANGE, "bytes=9999-10000"))
                .andExpect(status().isRequestedRangeNotSatisfiable())
                .andExpect(header().string(CONTENT_RANGE, "bytes */" + audio.length));
        delivered(get(grant.url()).cookie(grant.cookie()).header(RANGE, "bytes=0-1,4-6"))
                .andExpect(status().isRequestedRangeNotSatisfiable());

        var download = grant(LIBRARY + "/" + id(uploadedText) + "/access", owner);
        delivered(get(download.url()).cookie(download.cookie())).andExpect(status().isOk())
                .andExpect(header().string(CONTENT_DISPOSITION, containsString("attachment")))
                .andExpect(content().bytes(document));
        mvc.perform(get(download.url()).cookie(grant.cookie())).andExpect(status().isNotFound());

        String key = jdbc.sql("select storage_key from media_assets where id = ?")
                .param(UUID.fromString(id(uploadedVideo))).query(String.class).single();
        try (var client = HttpClient.newHttpClient()) {
            var request = HttpRequest.newBuilder(URI.create(storageEndpoint() + "/" + BUCKET + "/" + key))
                    .timeout(Duration.ofSeconds(5)).GET().build();
            assertThat(client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);
        }
    }

    @Test
    void rejectsUnsupportedFilesUnsafeFilenamesOversizeAndMissingCsrf() throws Exception {
        var owner = creator();
        var ordinary = account(false);
        byte[] image = png(12, 12);
        mvc.perform(uploadRequest("IMAGE", "sample.png", "image/png", image)).andExpect(status().isForbidden());
        mvc.perform(csrf(uploadRequest("IMAGE", "sample.png", "image/png", image))
                .header(AUTHORIZATION, ordinary.bearer())).andExpect(status().isForbidden());
        mvc.perform(uploadRequest("IMAGE", "sample.png", "image/png", image)
                .header(AUTHORIZATION, owner.bearer())).andExpect(status().isForbidden());
        postFile(owner, "IMAGE", "fake.jpg", "image/jpeg", image).andExpect(status().isUnsupportedMediaType());
        postFile(owner, "VIDEO", "bad.webm", "video/webm", new byte[]{0x1a, 0x45, (byte) 0xdf, (byte) 0xa3})
                .andExpect(status().isUnsupportedMediaType());
        postFile(owner, "DOCUMENT", "script.html", "text/html", "<script>".getBytes(StandardCharsets.UTF_8))
                .andExpect(status().isUnsupportedMediaType());
        postFile(owner, "DOCUMENT", "too-big.txt", "text/plain", "x".repeat(3001).getBytes(StandardCharsets.UTF_8))
                .andExpect(status().is(413));
        postFile(owner, "DOCUMENT", "empty.txt", "text/plain", new byte[0]).andExpect(status().isBadRequest());
        postFile(owner, "DOCUMENT", "../unsafe.txt", "text/plain", new byte[]{'x'})
                .andExpect(status().isBadRequest());
        authenticated(get(LIBRARY + "/quota"), owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.usedBytes").value(0)).andExpect(jsonPath("$.reservedBytes").value(0));
    }

    @Test
    void rechecksFollowerGrantAfterUnfollowAndOmitsLockedAttachments() throws Exception {
        var owner = creator();
        var follower = account(false);
        byte[] payload = "Only the authorized attachment downloader should see this fixture.".getBytes(StandardCharsets.UTF_8);
        var asset = upload(owner, "DOCUMENT", "followers-only.txt", "text/plain", payload);
        var post = draft(owner, "FOLLOWERS_ONLY");
        var attachment = read(attach(owner, post, List.of(attachmentInput(asset))).andExpect(status().isOk()));
        String suffix = "/media/" + id(attachment.path("attachments").get(0));
        String path = publicPost(owner, post);
        mvc.perform(get(path + suffix + "/access")).andExpect(status().isNotFound());
        publish(owner, post, attachment.path("version").asLong());
        mvc.perform(get(path)).andExpect(status().isOk()).andExpect(jsonPath("$.access").value("LOCKED"))
                .andExpect(jsonPath("$.content").doesNotExist()).andExpect(jsonPath("$.attachments").doesNotExist())
                .andExpect(content().string(org.hamcrest.Matchers.not(containsString("followers-only.txt"))));
        authenticated(get(path + suffix + "/access"), follower).andExpect(status().isNotFound());

        write(put(CREATORS + "/" + owner.slug() + "/follow"), follower, null).andExpect(status().isNoContent());
        authenticated(get(path), follower).andExpect(status().isOk())
                .andExpect(jsonPath("$.attachments[0].media.id").value(id(asset)));
        authenticated(get("/api/v1/feed/following"), follower).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].attachments").doesNotExist());
        var grant = grant(path + suffix + "/access", follower);
        delivered(get(grant.url()).cookie(grant.cookie())).andExpect(status().isOk()).andExpect(content().bytes(payload));

        write(delete(CREATORS + "/" + owner.slug() + "/follow"), follower, null).andExpect(status().isNoContent());
        mvc.perform(get(grant.url()).cookie(grant.cookie())).andExpect(status().isNotFound());
        authenticated(get(path + suffix + "/access"), follower).andExpect(status().isNotFound());
        authenticated(get(path), follower).andExpect(status().isOk()).andExpect(jsonPath("$.attachments").doesNotExist());
    }

    @Test
    void permitsPublicAttachmentsButNeverGrantsPaidAttachmentsToFollowersOrOtherCreators() throws Exception {
        var owner = creator();
        var other = creator();
        var publicAsset = upload(owner, "DOCUMENT", "public.txt", "text/plain", new byte[]{'p'});
        var publicPost = draft(owner, "PUBLIC");
        var publicAttachment = read(attach(owner, publicPost, List.of(attachmentInput(publicAsset)))
                .andExpect(status().isOk()));
        var publicPath = publicPost(owner, publicPost);
        String publicAccess = publicPath + "/media/" + id(publicAttachment.path("attachments").get(0)) + "/access";
        long publicVersion = publicAttachment.path("version").asLong();
        publish(owner, publicPost, publicVersion);
        var guestGrant = grant(publicAccess, null);
        delivered(get(guestGrant.url()).cookie(guestGrant.cookie())).andExpect(status().isOk()).andExpect(content().bytes(new byte[]{'p'}));
        jdbc.sql("update posts set platform_hidden_at = clock_timestamp() where id = :id")
                .param("id", UUID.fromString(id(publicPost))).update();
        mvc.perform(get(guestGrant.url()).cookie(guestGrant.cookie())).andExpect(status().isNotFound());
        mvc.perform(get(publicAccess)).andExpect(status().isNotFound());
        jdbc.sql("update posts set platform_hidden_at = null where id = :id")
                .param("id", UUID.fromString(id(publicPost))).update();
        var restoredGrant = grant(publicAccess, null);
        delivered(get(restoredGrant.url()).cookie(restoredGrant.cookie()))
                .andExpect(status().isOk()).andExpect(content().bytes(new byte[]{'p'}));

        var paidAsset = upload(owner, "DOCUMENT", "paid-notes.txt", "text/plain", new byte[]{'s'});
        var paidPost = draft(owner, "MEMBERS_ONLY");
        var paidAttachment = read(attach(owner, paidPost, List.of(attachmentInput(paidAsset))).andExpect(status().isOk()));
        String paidPath = publicPost(owner, paidPost);
        String paidAccess = paidPath + "/media/" + id(paidAttachment.path("attachments").get(0)) + "/access";
        var ownerPreview = grant(LIBRARY + "/" + id(paidAsset) + "/access", owner);
        delivered(get(ownerPreview.url()).cookie(ownerPreview.cookie())).andExpect(status().isOk());
        publish(owner, paidPost, paidAttachment.path("version").asLong());
        write(put(CREATORS + "/" + owner.slug() + "/follow"), other, null).andExpect(status().isNoContent());
        mvc.perform(get(paidAccess)).andExpect(status().isNotFound());
        authenticated(get(paidAccess), other).andExpect(status().isNotFound());
        authenticated(get(paidPath), other).andExpect(status().isOk())
                .andExpect(jsonPath("$.content").doesNotExist()).andExpect(jsonPath("$.attachments").doesNotExist());

        write(post(POSTS + "/" + id(publicPost) + "/unpublish").param("version", Long.toString(publicVersion + 1)), owner, null)
                .andExpect(status().isOk());
        mvc.perform(get(guestGrant.url()).cookie(guestGrant.cookie())).andExpect(status().isNotFound());
        mvc.perform(get(publicAccess)).andExpect(status().isNotFound());
    }

    @Test
    void checksEveryPremiumVariantAndRangeAgainstCurrentAccessAndMediaSession() throws Exception {
        var owner = creator();
        var subscriber = account(false);
        var stranger = account(false);
        var eligible = Map.of(owner.creator(), Set.of(UUID.randomUUID()));
        when(entitlements.qualifyingTiers(eq(subscriber.user()), eq(List.of(owner.creator())), any()))
                .thenReturn(eligible);
        byte[] audio = wave();
        byte[] video = webm();
        byte[] text = "Premium download fixture".getBytes(StandardCharsets.UTF_8);
        var assets = List.of(upload(owner, "IMAGE", "premium-image.png", "image/png", png(200, 180)),
                upload(owner, "VIDEO", "premium-video.webm", "video/webm", video),
                upload(owner, "AUDIO", "premium-audio.wav", "audio/wav", audio),
                upload(owner, "DOCUMENT", "premium-document.txt", "text/plain", text));
        var draft = draft(owner, "MEMBERS_ONLY");
        var attached = read(attach(owner, draft, assets.stream().map(AdvancedMediaIntegrationTest::attachmentInput).toList())
                .andExpect(status().isOk()));
        long version = attached.path("version").asLong();
        publish(owner, draft, version);
        String path = publicPost(owner, draft);
        var imagePath = path + "/media/" + id(attached.path("attachments").get(0));
        var videoPath = path + "/media/" + id(attached.path("attachments").get(1));
        var audioPath = path + "/media/" + id(attached.path("attachments").get(2));
        var documentPath = path + "/media/" + id(attached.path("attachments").get(3));
        authenticated(get(path), subscriber).andExpect(status().isOk())
                .andExpect(jsonPath("$.attachments.length()").value(4)).andExpect(jsonPath("$.following").value(false));
        authenticated(get(path), stranger).andExpect(status().isOk()).andExpect(jsonPath("$.access").value("LOCKED"))
                .andExpect(jsonPath("$.content").doesNotExist()).andExpect(jsonPath("$.attachments").doesNotExist())
                .andExpect(content().string(org.hamcrest.Matchers.not(containsString("premium-image.png"))));

        var image = grant(imagePath + "/access", subscriber);
        delivered(get(image.url()).cookie(image.cookie())).andExpect(status().isOk())
                .andExpect(content().contentType(assets.getFirst().path("contentType").asString()));
        var thumbnail = grant(get(imagePath + "/access").param("variant", "thumbnail"), subscriber, "/thumbnail");
        delivered(get(thumbnail.url()).cookie(thumbnail.cookie())).andExpect(status().isOk())
                .andExpect(content().contentType("image/jpeg"));
        var videoGrant = grant(videoPath + "/access", subscriber);
        delivered(get(videoGrant.url()).cookie(videoGrant.cookie()).header(RANGE, "bytes=0-7"))
                .andExpect(status().isPartialContent()).andExpect(header().string(CONTENT_RANGE, "bytes 0-7/" + video.length))
                .andExpect(content().bytes(java.util.Arrays.copyOfRange(video, 0, 8)));
        mvc.perform(head(videoGrant.url()).cookie(videoGrant.cookie()).header(RANGE, "bytes=8-15"))
                .andExpect(status().isPartialContent()).andExpect(content().string(""));
        var audioGrant = grant(audioPath + "/access", subscriber);
        delivered(get(audioGrant.url()).cookie(audioGrant.cookie())).andExpect(status().isOk()).andExpect(content().bytes(audio));
        var download = grant(documentPath + "/access", subscriber);
        delivered(get(download.url()).cookie(download.cookie())).andExpect(status().isOk())
                .andExpect(header().string(CONTENT_DISPOSITION, containsString("attachment"))).andExpect(content().bytes(text));

        authenticated(get(videoGrant.url()).cookie(videoGrant.cookie()).header(RANGE, "bytes=8-15"), stranger)
                .andExpect(status().isNotFound()).andExpect(header().doesNotExist(CONTENT_RANGE));
        authenticated(get(imagePath + "/access").param("variant", "thumbnail"), stranger).andExpect(status().isNotFound());
        mvc.perform(get(image.url()).cookie(thumbnail.cookie())).andExpect(status().isNotFound());
        var publicDraft = draft(owner, "PUBLIC");
        publish(owner, publicDraft, publicDraft.path("version").asLong());
        authenticated(get(publicPost(owner, publicDraft) + videoPath.substring(path.length()) + "/access"), subscriber)
                .andExpect(status().isNotFound());

        when(entitlements.qualifyingTiers(eq(subscriber.user()), eq(List.of(owner.creator())), any())).thenReturn(Map.of());
        mvc.perform(get(videoGrant.url()).cookie(videoGrant.cookie()).header(RANGE, "bytes=8-15"))
                .andExpect(status().isNotFound()).andExpect(header().doesNotExist(CONTENT_RANGE));
        mvc.perform(head(thumbnail.url()).cookie(thumbnail.cookie()).header(IF_NONE_MATCH, "*"))
                .andExpect(status().isNotFound()).andExpect(header().doesNotExist(CONTENT_DISPOSITION));
        mvc.perform(get(download.url()).cookie(download.cookie())).andExpect(status().isNotFound())
                .andExpect(content().string(org.hamcrest.Matchers.not(containsString("Premium download fixture"))));
        authenticated(get(path), subscriber).andExpect(status().isOk()).andExpect(jsonPath("$.access").value("LOCKED"));

        when(entitlements.qualifyingTiers(eq(subscriber.user()), eq(List.of(owner.creator())), any())).thenReturn(eligible);
        jdbc.sql("update users set status = 'BANNED' where id = ?").param(subscriber.user()).update();
        mvc.perform(get(videoGrant.url()).cookie(videoGrant.cookie()).header(RANGE, "bytes=8-15")).andExpect(status().isNotFound());
        jdbc.sql("update users set status = 'ACTIVE' where id = ?").param(subscriber.user()).update();
        jdbc.sql("update auth_sessions set revoked_at = now() where user_id = ?").param(subscriber.user()).update();
        mvc.perform(get(videoGrant.url()).cookie(videoGrant.cookie()).header(RANGE, "bytes=8-15")).andExpect(status().isNotFound());
        var ownerGrant = grant(videoPath + "/access", owner);
        write(post(POSTS + "/" + id(draft) + "/unpublish").param("version", Long.toString(version + 1)), owner, null)
                .andExpect(status().isOk());
        mvc.perform(get(ownerGrant.url()).cookie(ownerGrant.cookie()).header(RANGE, "bytes=8-15")).andExpect(status().isNotFound());
    }

    @Test
    void protectsAttachmentVersionsOwnershipOrderingAndReferencedAssets() throws Exception {
        var owner = creator();
        var other = creator();
        var draft = draft(owner, "PUBLIC");
        var first = upload(owner, "IMAGE", "first.png", "image/png", png(12, 12));
        var second = upload(owner, "DOCUMENT", "second.txt", "text/plain", new byte[]{'x'});
        var foreign = upload(other, "DOCUMENT", "foreign.txt", "text/plain", new byte[]{'y'});
        authenticated(get(LIBRARY + "/" + id(first)), other).andExpect(status().isNotFound());
        write(delete(LIBRARY + "/" + id(first)), other, null).andExpect(status().isNotFound());
        var saved = read(attach(owner, draft, List.of(attachmentInput(second), attachmentInput(first)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.attachments[0].media.id").value(id(second)))
                .andExpect(jsonPath("$.attachments[1].altText").value("Descriptive alternative")));
        attach(owner, draft, List.of()).andExpect(status().isConflict());
        var current = versioned(draft, saved.path("version").asLong());
        attach(owner, current, List.of(attachmentInput(foreign))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("post_media_unavailable"));
        authenticated(get(POSTS + "/" + id(draft) + "/attachments"), owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.attachments[0].media.id").value(id(second)))
                .andExpect(jsonPath("$.attachments[1].media.id").value(id(first)));
        assertThatThrownBy(() -> jdbc.sql("""
                insert into post_media (id, post_id, media_id, creator_id, sort_order, caption, alt_text)
                values (?, ?, ?, ?, 2, '', '')
                """).params(UUID.randomUUID(), UUID.fromString(id(draft)), UUID.fromString(id(foreign)), owner.creator()).update())
                .isInstanceOf(DataIntegrityViolationException.class);
        write(delete(LIBRARY + "/" + id(second)), owner, null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("media_referenced"));
        attach(owner, current, List.of(attachmentInput(first))).andExpect(status().isOk());
        authenticated(get(LIBRARY + "/" + id(second)), owner).andExpect(status().isOk());
        long beforeDelete = read(authenticated(get(LIBRARY + "/quota"), owner).andExpect(status().isOk()))
                .path("usedBytes").asLong();
        write(delete(LIBRARY + "/" + id(second)), owner, null).andExpect(status().isNoContent());
        authenticated(get(LIBRARY + "/" + id(second)), owner).andExpect(status().isNotFound());
        authenticated(get(LIBRARY + "/quota"), owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.usedBytes").value(beforeDelete - second.path("sizeBytes").asLong()));
    }

    @Test
    void concurrentQuotaReservationsPermitOnlyOneUploadAndDeleteReleasesUsedCapacity() throws Exception {
        var owner = creator();
        byte[] bytes = "a".repeat(2500).getBytes(StandardCharsets.UTF_8);
        var ready = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> competitiveUpload(owner, bytes, ready, release, "first.txt"));
            var second = executor.submit(() -> competitiveUpload(owner, bytes, ready, release, "second.txt"));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            release.countDown();
            var results = List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
            assertThat(results.stream().map(result -> result.getResponse().getStatus()).toList()).containsExactlyInAnyOrder(201, 409);
            JsonNode denied = json.readTree(results.stream().filter(result -> result.getResponse().getStatus() == 409)
                    .findFirst().orElseThrow().getResponse().getContentAsByteArray());
            assertThat(denied.path("code").asString()).isEqualTo("media_quota_exceeded");
        }
        authenticated(get(LIBRARY + "/quota"), owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.usedBytes").value(bytes.length)).andExpect(jsonPath("$.reservedBytes").value(0));
        JsonNode items = read(authenticated(get(LIBRARY), owner).andExpect(status().isOk())).path("items");
        assertThat(items.size()).isEqualTo(1);
        write(delete(LIBRARY + "/" + id(items.get(0))), owner, null).andExpect(status().isNoContent());
        authenticated(get(LIBRARY + "/quota"), owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.availableBytes").value(4096));
    }

    @Test
    void selectedTierAttachmentsAndThumbnailsRemainLockedForFollowingStaff() throws Exception {
        var owner = creator();
        var staff = account(false);
        jdbc.sql("""
                insert into user_roles (user_id, role_id)
                select ?, id from roles where name in ('ADMIN', 'MODERATOR')
                """).param(staff.user()).update();
        write(put(CREATORS + "/" + owner.slug() + "/follow"), staff, null).andExpect(status().isNoContent());
        String tierPath = CREATORS + "/me/tiers/" + id(read(write(post(CREATORS + "/me/tiers"), owner,
                Map.of("name", "Fixture tier", "description", "Reading room"))
                .andExpect(status().isCreated())));
        write(put(tierPath + "/prices/monthly"), owner, json.readTree("""
                {"currency":"USD","amountMinor":1200,"expectedCurrentPriceId":null}
                """)).andExpect(status().isOk());
        write(post(tierPath + "/publish"), owner, null).andExpect(status().isOk());
        var draft = read(write(post(POSTS), owner, Map.of(
                "title", "Tier media fixture", "audience", "SELECTED_TIERS",
                "teaser", "Public selected-tier teaser", "tierIds", List.of(tierPath.substring(tierPath.lastIndexOf('/') + 1)),
                "content", List.of(Map.of("type", "paragraph", "spans", List.of(Map.of("text", "Synthetic document"))))))
                .andExpect(status().isCreated()));
        var thumbnailImage = upload(owner, "IMAGE", "private-image.png", "image/png", png(200, 180));
        var updated = read(attach(owner, draft, List.of(attachmentInput(thumbnailImage))).andExpect(status().isOk()));
        publish(owner, draft, updated.path("version").asLong());
        String external = publicPost(owner, draft);
        String access = external + "/media/" + id(updated.path("attachments").get(0)) + "/access";
        authenticated(get(external), staff).andExpect(status().isOk())
                .andExpect(jsonPath("$.content").doesNotExist()).andExpect(jsonPath("$.attachments").doesNotExist());
        authenticated(get(access).param("variant", "thumbnail"), staff).andExpect(status().isNotFound());
        authenticated(get(access), staff).andExpect(status().isNotFound());
        authenticated(get(LIBRARY + "/" + id(thumbnailImage) + "/access"), staff).andExpect(status().isForbidden());
    }

    @Test
    void recoveryDeletesExpiredPendingObjectsOnceAndKeepsReadyUnattachedObjects() throws Exception {
        var owner = creator();
        var expired = upload(owner, "DOCUMENT", "abandoned.txt", "text/plain", new byte[]{'a'});
        var failed = upload(owner, "DOCUMENT", "failed.txt", "text/plain", new byte[]{'b'});
        var ready = upload(owner, "DOCUMENT", "keep.txt", "text/plain", new byte[]{'c'});
        UUID expiredId = UUID.fromString(id(expired));
        UUID failedId = UUID.fromString(id(failed));
        UUID readyId = UUID.fromString(id(ready));
        String expiredKey = objectKey(expiredId);
        String failedKey = objectKey(failedId);
        String readyKey = objectKey(readyId);
        jdbc.sql("""
                update media_assets set status = 'UPLOADING', updated_at = now() - interval '2 hours' where id = ?
                """).param(expiredId).update();
        jdbc.sql("""
                update media_assets set status = 'FAILED', updated_at = now() - interval '2 hours' where id = ?
                """).param(failedId).update();
        try (var client = MinioClient.builder().endpoint(storageEndpoint()).credentials(ACCESS_KEY, SECRET_KEY).build()) {
            assertThat(client.statObject(stat(expiredKey)).size()).isEqualTo(1);
            assertThat(client.statObject(stat(failedKey)).size()).isEqualTo(1);
            library.cleanup();
            library.cleanup();
            assertThatThrownBy(() -> client.statObject(stat(expiredKey))).isInstanceOf(ErrorResponseException.class);
            assertThatThrownBy(() -> client.statObject(stat(failedKey))).isInstanceOf(ErrorResponseException.class);
            assertThat(client.statObject(stat(readyKey)).size()).isEqualTo(1);
        }
        assertThat(jdbc.sql("""
                select status from media_assets where id in (?, ?) and deleted_at is not null
                """).params(expiredId, failedId).query(String.class).list()).containsExactly("DELETED", "DELETED");
        authenticated(get(LIBRARY + "/quota"), owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.usedBytes").value(1)).andExpect(jsonPath("$.reservedBytes").value(0));
    }

    @Test
    void compensatesReservationWhenObjectWriteFails() throws Exception {
        var owner = creator();
        doThrow(storageUnavailable()).when(objectStorage).put(anyString(), any(Path.class), anyLong(), eq("text/plain"));
        try {
            postFile(owner, "DOCUMENT", "storage-write-failure.txt", "text/plain", new byte[]{'a'})
                    .andExpect(status().isServiceUnavailable());
        } finally {
            doCallRealMethod().when(objectStorage).put(anyString(), any(Path.class), anyLong(), eq("text/plain"));
        }
        assertReclaimed("storage-write-failure.txt");
        authenticated(get(LIBRARY + "/quota"), owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.usedBytes").value(0)).andExpect(jsonPath("$.reservedBytes").value(0));
    }

    @Test
    void removesAnObjectIfTheDatabaseCannotFinalizeItsUpload() throws Exception {
        var owner = creator();
        jdbc.sql("""
                alter table media_assets add constraint test_finalize_failure
                check (display_name <> 'database-finalization-failure.txt' or status <> 'READY')
                """).update();
        try {
            postFile(owner, "DOCUMENT", "database-finalization-failure.txt", "text/plain", new byte[]{'b'})
                    .andExpect(status().isInternalServerError());
            assertReclaimed("database-finalization-failure.txt");
        } finally {
            jdbc.sql("alter table media_assets drop constraint test_finalize_failure").update();
        }
    }

    @Test
    void failedRemovalKeepsUsingQuotaUntilSafeCleanupDeletesTheObject() throws Exception {
        var owner = creator();
        var asset = upload(owner, "DOCUMENT", "storage-delete-failure.txt", "text/plain", new byte[]{'c'});
        UUID assetId = UUID.fromString(id(asset));
        String key = objectKey(assetId);
        doThrow(storageUnavailable()).when(objectStorage).delete(key);
        try {
            write(delete(LIBRARY + "/" + assetId), owner, null).andExpect(status().isServiceUnavailable());
            authenticated(get(LIBRARY + "/quota"), owner).andExpect(status().isOk())
                    .andExpect(jsonPath("$.usedBytes").value(1));
            authenticated(get(LIBRARY + "/" + assetId + "/access"), owner).andExpect(status().isNotFound());
        } finally {
            doCallRealMethod().when(objectStorage).delete(key);
        }
        jdbc.sql("update media_assets set updated_at = now() - interval '2 hours' where id = ?")
                .param(assetId).update();
        library.cleanup();
        assertReclaimed("storage-delete-failure.txt");
        authenticated(get(LIBRARY + "/quota"), owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.usedBytes").value(0));
    }

    @Test
    void attachmentAndRemovalCannotBothSucceedConcurrently() throws Exception {
        var owner = creator();
        var asset = upload(owner, "DOCUMENT", "race-note.txt", "text/plain", new byte[]{'a'});
        var draft = draft(owner, "PUBLIC");
        var ready = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var attaching = executor.submit(() -> {
                ready.countDown();
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Competing writes did not start.");
                }
                return attach(owner, draft, List.of(attachmentInput(asset))).andReturn().getResponse().getStatus();
            });
            var removing = executor.submit(() -> {
                ready.countDown();
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Competing writes did not start.");
                }
                return write(delete(LIBRARY + "/" + id(asset)), owner, null).andReturn().getResponse().getStatus();
            });
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            release.countDown();
            int attached = attaching.get(15, TimeUnit.SECONDS);
            int removed = removing.get(15, TimeUnit.SECONDS);
            assertThat(List.of(attached, removed)).isIn(List.of(200, 409), List.of(409, 204));
            assertThat(jdbc.sql("select count(*) from post_media where media_id = ?")
                    .param(UUID.fromString(id(asset))).query(Long.class).single()).isEqualTo(attached == 200 ? 1L : 0L);
        }
    }

    @Test
    void reservesAnUploadSlotBeforeDispatchAndRejectsAnExcessRequest() throws Exception {
        var owners = List.of(creator(), creator(), creator(), creator());
        var active = new CountDownLatch(3);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            active.countDown();
            if (!release.await(15, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Upload gate did not open.");
            }
            return invocation.callRealMethod();
        }).when(objectStorage).put(anyString(), any(Path.class), anyLong(), eq("text/plain"));
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = owners.subList(0, 3).stream().map(owner -> executor.submit(() ->
                    postFile(owner, "DOCUMENT", "occupy-slot.txt", "text/plain", new byte[]{'a'})
                            .andReturn().getResponse().getStatus())).toList();
            try {
                assertThat(active.await(10, TimeUnit.SECONDS)).isTrue();
                postFile(owners.getLast(), "DOCUMENT", "excess-upload.txt", "text/plain", new byte[]{'b'})
                        .andExpect(status().isTooManyRequests())
                        .andExpect(jsonPath("$.code").value("media_busy"));
            } finally {
                release.countDown();
            }
            for (var result : results) {
                assertThat(result.get(15, TimeUnit.SECONDS)).isEqualTo(201);
            }
        } finally {
            doCallRealMethod().when(objectStorage).put(anyString(), any(Path.class), anyLong(), eq("text/plain"));
        }
    }

    private void assertReclaimed(String name) throws Exception {
        String key = jdbc.sql("""
                select storage_key from media_assets where display_name = ? and status = 'DELETED'
                """).param(name).query(String.class).single();
        try (var client = MinioClient.builder().endpoint(storageEndpoint()).credentials(ACCESS_KEY, SECRET_KEY).build()) {
            assertThatThrownBy(() -> client.statObject(stat(key))).isInstanceOf(ErrorResponseException.class);
        }
    }

    private static ApiProblem storageUnavailable() {
        return new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "media_unavailable", "Fixture storage failure.");
    }

    private String objectKey(UUID asset) {
        return jdbc.sql("select storage_key from media_assets where id = ?").param(asset).query(String.class).single();
    }

    private static StatObjectArgs stat(String key) {
        return StatObjectArgs.builder().bucket(BUCKET).region("us-east-1").object(key).build();
    }

    private MvcResult competitiveUpload(Account owner, byte[] bytes, CountDownLatch ready, CountDownLatch release,
                                        String filename) throws Exception {
        ready.countDown();
        if (!release.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Competing uploads did not start.");
        }
        return postFile(owner, "DOCUMENT", filename, "text/plain", bytes).andReturn();
    }

    private JsonNode upload(Account owner, String category, String filename, String mime, byte[] data) throws Exception {
        return read(postFile(owner, category, filename, mime, data).andExpect(status().isCreated()));
    }

    private ResultActions postFile(Account owner, String category, String filename, String mime, byte[] data)
            throws Exception {
        return mvc.perform(csrf(uploadRequest(category, filename, mime, data)).header(AUTHORIZATION, owner.bearer()));
    }

    private static AbstractMockHttpServletRequestBuilder<?> uploadRequest(String type, String name, String mime, byte[] data) {
        return multipart(LIBRARY).file(new MockMultipartFile("file", name, mime, data)).param("category", type);
    }

    private JsonNode draft(Account owner, String audience) throws Exception {
        return read(write(post(POSTS), owner, Map.of(
                "title", "Media fixture " + UUID.randomUUID().toString().substring(0, 8),
                "audience", audience, "teaser", "Explicitly public teaser",
                "content", List.of(Map.of("type", "paragraph", "spans", List.of(Map.of("text", "Synthetic post fixture"))))))
                .andExpect(status().isCreated()));
    }

    private ResultActions attach(Account owner, JsonNode post, List<Map<String, String>> attachments) throws Exception {
        return write(put(POSTS + "/" + id(post) + "/attachments"), owner,
                Map.of("version", post.path("version").asLong(), "attachments", attachments));
    }

    private void publish(Account owner, JsonNode post, long version) throws Exception {
        write(post(POSTS + "/" + id(post) + "/publish").param("version", Long.toString(version)), owner, null)
                .andExpect(status().isOk());
    }

    private static Map<String, String> attachmentInput(JsonNode media) {
        return Map.of("mediaId", id(media), "caption", "Media caption", "altText", "Descriptive alternative");
    }

    private static JsonNode versioned(JsonNode source, long version) {
        var fields = tools.jackson.databind.node.JsonNodeFactory.instance.objectNode();
        fields.put("id", id(source));
        fields.put("version", version);
        return fields;
    }

    private Grant grant(String path, Account account) throws Exception {
        return grant(get(path), account, "/content");
    }

    private Grant grant(MockHttpServletRequestBuilder request, Account account, String expectedSuffix) throws Exception {
        var result = (account == null ? mvc.perform(request) : authenticated(request, account))
                .andExpect(status().isOk()).andReturn();
        var payload = json.readTree(result.getResponse().getContentAsByteArray());
        String url = payload.path("url").asString();
        assertThat(url).startsWith("/api/v1/").endsWith(expectedSuffix).doesNotContain("?");
        String setCookie = result.getResponse().getHeader(SET_COOKIE);
        assertThat(setCookie).contains("HttpOnly", "SameSite=", "Path=" + url);
        String pair = setCookie.split(";", 2)[0];
        int separator = pair.indexOf('=');
        return new Grant(url, new Cookie(pair.substring(0, separator), pair.substring(separator + 1)));
    }

    private ResultActions delivered(MockHttpServletRequestBuilder request) throws Exception {
        var response = mvc.perform(request);
        var result = response.andReturn();
        return result.getRequest().isAsyncStarted() ? mvc.perform(asyncDispatch(result)) : response;
    }

    private JsonNode read(ResultActions actions) throws Exception {
        return json.readTree(actions.andReturn().getResponse().getContentAsByteArray());
    }

    private ResultActions authenticated(MockHttpServletRequestBuilder request, Account account) throws Exception {
        return mvc.perform(request.header(AUTHORIZATION, account.bearer()));
    }

    private ResultActions write(MockHttpServletRequestBuilder request, Account account, Object payload) throws Exception {
        if (payload != null) {
            request.contentType(APPLICATION_JSON).content(json.writeValueAsString(payload));
        }
        return mvc.perform(csrf(request).header(AUTHORIZATION, account.bearer()));
    }

    private <T extends AbstractMockHttpServletRequestBuilder<?>> T csrf(T request) throws Exception {
        var result = mvc.perform(get("/api/v1/auth/csrf")).andExpect(status().isOk()).andReturn().getResponse();
        String pair = result.getHeader(SET_COOKIE).split(";", 2)[0];
        request.cookie(new Cookie("CH-API-XSRF", pair.substring("CH-API-XSRF=".length())));
        request.header("X-XSRF-TOKEN", json.readTree(result.getContentAsByteArray()).path("token").asString());
        return request;
    }

    private Account creator() {
        return account(true);
    }

    private Account account(boolean creator) {
        UUID user = UUID.randomUUID();
        UUID session = UUID.randomUUID();
        String accountName = "media_" + user.toString().substring(0, 12).replace("-", "");
        jdbc.sql("insert into users (id, email, username, password_hash, status) values (?, ?, ?, ?, 'ACTIVE')")
                .params(user, accountName + "@example.test", accountName, "$argon2id$synthetic_media_fixture").update();
        jdbc.sql("insert into user_profiles (user_id, display_name) values (?, 'Media fixture')").param(user).update();
        jdbc.sql("insert into user_roles (user_id, role_id) select ?, id from roles where name = 'USER' or name = ?")
                .params(user, creator ? "CREATOR" : "USER").update();
        jdbc.sql("""
                insert into auth_sessions (id, user_id, family_id, created_at, expires_at, last_activity_at)
                values (?, ?, ?, now(), now() + interval '1 hour', now())
                """).params(session, user, session).update();
        String slug = "media-" + accountName.substring("media_".length());
        UUID creatorId = creator ? jdbc.sql("""
                insert into creator_profiles
                    (user_id, slug, display_name, about, tagline, publication_status, published_at,
                     onboarding_rules_version, onboarding_accepted_at)
                values (?, ?, 'Media fixture', 'About media', 'Fixture studio', 'PUBLISHED', now(),
                        'creator-guidelines-v1', now()) returning id
                """).params(user, slug).query(UUID.class).single() : null;
        return new Account(user, creatorId, slug, "Bearer " + accessTokens.issue(user, session, Set.of(GlobalRole.USER), Instant.now()));
    }

    private static String id(JsonNode node) {
        return node.path("id").asString();
    }

    private static String publicPost(Account owner, JsonNode post) {
        return CREATORS + "/" + owner.slug() + "/posts/" + post.path("slug").asString();
    }

    private static byte[] png(int width, int height) throws Exception {
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", output);
        return output.toByteArray();
    }

    private static byte[] wave() {
        int bytes = 1024;
        ByteBuffer data = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN);
        data.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + bytes);
        data.put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16);
        data.putShort((short) 1).putShort((short) 1).putInt(8000).putInt(8000).putShort((short) 1).putShort((short) 8);
        data.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(bytes);
        for (int i = 0; i < bytes; i++) {
            data.put((byte) (127 + i % 23));
        }
        return data.array();
    }

    private static byte[] webm() throws Exception {
        try (InputStream fixture = AdvancedMediaIntegrationTest.class.getResourceAsStream("/media/synthetic-vp8.webm.b64")) {
            assertThat(fixture).isNotNull();
            return Base64.getMimeDecoder().decode(fixture.readAllBytes());
        }
    }

    private static String storageEndpoint() {
        return "http://" + STORAGE.getHost() + ":" + STORAGE.getMappedPort(8333);
    }

    private record Account(UUID user, UUID creator, String slug, String bearer) {}

    private record Grant(String url, Cookie cookie) {}
}
