package com.creatorhub.user;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import javax.imageio.ImageIO;

import com.creatorhub.auth.security.AccessTokens;
import com.creatorhub.media.ProfileMedia;
import com.creatorhub.media.ProfileMedia.Purpose;
import io.minio.ListObjectsArgs;
import io.minio.MinioClient;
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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.HttpHeaders.SET_COOKIE;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "creatorhub.media.max-dimension=3000")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Testcontainers
class ProfileMediaIntegrationTest {
    private static final String BUCKET = "profile-media-test";
    private static final String ACCESS_KEY = UUID.randomUUID().toString().replace("-", "").substring(0, 20);
    private static final String SECRET_KEY = UUID.randomUUID().toString().replace("-", "");
    private static final String PREFIX = "/api/v1/users/me";
    private static final String CREATOR_PREFIX = "/api/v1/creators/me";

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
    static void mediaProperties(DynamicPropertyRegistry registry) {
        registry.add("creatorhub.media.endpoint", ProfileMediaIntegrationTest::endpoint);
        registry.add("creatorhub.media.access-key", () -> ACCESS_KEY);
        registry.add("creatorhub.media.secret-key", () -> SECRET_KEY);
        registry.add("creatorhub.media.bucket", () -> BUCKET);
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient jdbc;
    @Autowired ProfileImages images;
    @Autowired ProfileMedia media;
    @Autowired AccessTokens accessTokens;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void storesPrivateAvatarAndCoverAndAppliesLiveVisibility() throws Exception {
        UUID owner = newAccount();
        UUID viewer = newAccount();
        String avatar = upload(owner, "/avatar", png(600, 300));
        String cover = upload(owner, "/cover", png(2400, 600));

        assertImage(avatar, owner, 512, 256);
        assertImage(cover, owner, 1920, 480);
        mvc.perform(get(avatar)).andExpect(status().isNotFound());
        mvc.perform(get(avatar).header(AUTHORIZATION, bearer(viewer)))
                .andExpect(status().isNotFound());

        String object = jdbc.sql("select storage_key from media_assets where id = ?")
                .params(id(avatar)).query(String.class).single();
        var directRequest = HttpRequest.newBuilder(URI.create(endpoint() + "/" + BUCKET + "/" + object))
                .timeout(Duration.ofSeconds(5)).GET().build();
        try (var client = HttpClient.newHttpClient()) {
            assertThat(client.send(directRequest, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);
        }

        visibility(owner, "REGISTERED_USERS");
        mvc.perform(get(avatar)).andExpect(status().isNotFound());
        assertImage(avatar, viewer, 512, 256);

        visibility(owner, "PUBLIC");
        assertImage(avatar, null, 512, 256);
        jdbc.sql("update users set status = 'SUSPENDED', suspended_until = CURRENT_TIMESTAMP + interval '1 hour' where id = ?")
                .params(owner).update();
        mvc.perform(get(avatar)).andExpect(status().isNotFound());
        jdbc.sql("update users set suspended_until = CURRENT_TIMESTAMP - interval '1 minute' where id = ?")
                .params(owner).update();
        assertImage(avatar, null, 512, 256);
        jdbc.sql("update users set status = 'DEACTIVATED', suspended_until = null where id = ?")
                .params(owner).update();
        mvc.perform(get(cover)).andExpect(status().isNotFound());
    }

    @Test
    void rejectsUnsupportedContentOversizeAndMissingCsrf() throws Exception {
        UUID owner = newAccount();
        String bearer = bearer(owner);
        mvc.perform(multipart(PREFIX + "/avatar").file(file(png(12, 12))).header(AUTHORIZATION, bearer))
                .andExpect(status().isForbidden());
        mvc.perform(csrf(multipart(PREFIX + "/avatar").file(file(new byte[]{1, 2, 3})).header(AUTHORIZATION, bearer)))
                .andExpect(status().isUnsupportedMediaType());
        var mislabeled = new MockMultipartFile("file", "fixture.jpg", "image/jpeg", png(12, 12));
        mvc.perform(csrf(multipart(PREFIX + "/avatar").file(mislabeled).header(AUTHORIZATION, bearer)))
                .andExpect(status().isUnsupportedMediaType()).andExpect(jsonPath("$.code").value("image_type_mismatch"));
        mvc.perform(csrf(multipart(PREFIX + "/avatar").file(file(new byte[5 * 1024 * 1024 + 1]))
                        .header(AUTHORIZATION, bearer)))
                .andExpect(status().is(413));
        mvc.perform(csrf(multipart(PREFIX + "/avatar").file(file(png(3001, 1))).header(AUTHORIZATION, bearer)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("image_dimensions_invalid"));
        assertThat(jdbc.sql("select count(*) from media_assets where owner_id = ?").params(owner).query(Long.class).single())
                .isZero();
    }

    @Test
    void replacementRemovesOldObjectsAndRollbackPreservesTheCurrentObject() throws Exception {
        UUID owner = newAccount();
        String current = upload(owner, "/avatar", png(12, 12));
        long baseline = objectCount();
        var prepared = media.prepare(Purpose.USER_AVATAR, new ByteArrayInputStream(png(24, 24)), -1, "image/png");
        var template = new TransactionTemplate(transactions);
        template.executeWithoutResult(transaction -> {
            images.replace(owner, Purpose.USER_AVATAR, prepared);
            transaction.setRollbackOnly();
        });
        assertImage(current, owner, 12, 12);
        assertThat(objectCount()).isEqualTo(baseline);
        String replacement = upload(owner, "/avatar", png(24, 24));
        assertThat(replacement).isNotEqualTo(current);
        mvc.perform(get(current).header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isNotFound());
        assertImage(replacement, owner, 24, 24);
        assertThat(objectCount()).isEqualTo(baseline);
        mvc.perform(csrf(delete(PREFIX + "/avatar").header(AUTHORIZATION, bearer(owner))))
                .andExpect(status().isNoContent());
        mvc.perform(get(replacement).header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isNotFound());
        assertThat(objectCount()).isEqualTo(baseline - 1);
    }

    @Test
    void creatorImagesFollowLivePublicationAndAccountStatusIndependentlyOfPersonalPrivacy() throws Exception {
        UUID owner = newCreator();
        UUID viewer = newAccount();
        String personal = upload(owner, "/avatar", png(12, 12));
        String avatar = uploadTo(owner, CREATOR_PREFIX + "/avatar", png(600, 300));
        String cover = uploadTo(owner, CREATOR_PREFIX + "/cover", png(2400, 600));

        assertImage(avatar, owner, 512, 256);
        assertImage(cover, owner, 1920, 480);
        mvc.perform(get(avatar)).andExpect(status().isNotFound());
        mvc.perform(get(cover).header(AUTHORIZATION, bearer(viewer))).andExpect(status().isNotFound());
        mvc.perform(csrf(multipart(CREATOR_PREFIX + "/avatar").file(file(png(12, 12)))
                .header(AUTHORIZATION, bearer(viewer)))).andExpect(status().isForbidden());

        jdbc.sql("update creator_profiles set publication_status = 'PUBLISHED', published_at = CURRENT_TIMESTAMP where user_id = ?")
                .params(owner).update();
        assertImage(avatar, null, 512, 256);
        mvc.perform(get(personal)).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/users/media/" + id(avatar)).header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/creators/media/" + id(personal)).header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isNotFound());

        jdbc.sql("update users set status = 'SUSPENDED', suspended_until = CURRENT_TIMESTAMP + interval '1 hour' where id = ?")
                .params(owner).update();
        mvc.perform(get(cover)).andExpect(status().isNotFound());
        jdbc.sql("update users set suspended_until = CURRENT_TIMESTAMP - interval '1 minute' where id = ?")
                .params(owner).update();
        assertImage(cover, null, 1920, 480);
        jdbc.sql("update creator_profiles set publication_status = 'UNPUBLISHED' where user_id = ?")
                .params(owner).update();
        mvc.perform(get(cover)).andExpect(status().isNotFound());
        assertImage(cover, owner, 1920, 480);
    }

    @Test
    void creatorReplacementKeepsPersonalAndOtherCreatorsImagesAndChecksDatabaseOwnership() throws Exception {
        UUID owner = newCreator();
        UUID other = newCreator();
        String personal = upload(owner, "/avatar", png(12, 12));
        String untouched = uploadTo(other, CREATOR_PREFIX + "/avatar", png(24, 24));
        String previous = uploadTo(owner, CREATOR_PREFIX + "/avatar", png(20, 20));
        long baseline = objectCount();

        assertThatThrownBy(() -> jdbc.sql("update creator_profiles set cover_media_id = ? where user_id = ?")
                .params(id(untouched), owner).update()).isInstanceOf(DataIntegrityViolationException.class);
        mvc.perform(multipart(CREATOR_PREFIX + "/avatar").file(file(png(22, 22))).header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isForbidden());
        String replacement = uploadTo(owner, CREATOR_PREFIX + "/avatar", png(22, 22));
        mvc.perform(get(previous).header(AUTHORIZATION, bearer(owner))).andExpect(status().isNotFound());
        assertImage(replacement, owner, 22, 22);
        assertImage(personal, owner, 12, 12);
        assertImage(untouched, other, 24, 24);
        assertThat(objectCount()).isEqualTo(baseline);
        mvc.perform(csrf(delete(CREATOR_PREFIX + "/avatar").header(AUTHORIZATION, bearer(owner))))
                .andExpect(status().isNoContent());
        mvc.perform(get(replacement).header(AUTHORIZATION, bearer(owner))).andExpect(status().isNotFound());
        assertThat(objectCount()).isEqualTo(baseline - 1);
        assertImage(personal, owner, 12, 12);
        assertImage(untouched, other, 24, 24);
    }

    private String upload(UUID owner, String path, byte[] png) throws Exception {
        return uploadTo(owner, PREFIX + path, png);
    }

    private String uploadTo(UUID owner, String path, byte[] png) throws Exception {
        MvcResult result = mvc.perform(csrf(multipart(path).file(file(png)).header(AUTHORIZATION, bearer(owner))))
                .andExpect(status().isOk()).andReturn();
        return json.readTree(result.getResponse().getContentAsByteArray()).get("url").asString();
    }

    private void assertImage(String path, UUID viewer, int width, int height) throws Exception {
        var request = get(path);
        if (viewer != null) {
            request.header(AUTHORIZATION, bearer(viewer));
        }
        byte[] binary = mvc.perform(request).andExpect(status().isOk()).andExpect(content().contentType("image/jpeg"))
                .andExpect(header().string("Cache-Control", "no-store")).andReturn().getResponse().getContentAsByteArray();
        var image = ImageIO.read(new ByteArrayInputStream(binary));
        assertThat(image.getWidth()).isEqualTo(width);
        assertThat(image.getHeight()).isEqualTo(height);
    }

    private static MockMultipartFile file(byte[] content) {
        return new MockMultipartFile("file", "fixture.png", "image/png", content);
    }

    private static byte[] png(int width, int height) throws Exception {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);
        return output.toByteArray();
    }

    private UUID newAccount() {
        UUID id = UUID.randomUUID();
        String username = "image_" + id.toString().substring(0, 8);
        jdbc.sql("insert into users (id, email, username, password_hash, status) values (?, ?, ?, ?, 'ACTIVE')")
                .params(id, username + "@example.test", username, "$argon2id$synthetic_image_test_hash").update();
        jdbc.sql("insert into user_profiles (user_id, display_name) values (?, ?)").params(id, username).update();
        jdbc.sql("insert into user_roles (user_id, role_id) select ?, id from roles where name = 'USER'").params(id).update();
        return id;
    }

    private UUID newCreator() {
        UUID owner = newAccount();
        jdbc.sql("insert into user_roles (user_id, role_id) select ?, id from roles where name = 'CREATOR'")
                .params(owner).update();
        jdbc.sql("""
                insert into creator_profiles
                    (user_id, slug, display_name, tagline, about, onboarding_rules_version, onboarding_accepted_at)
                values (?, ?, 'Creator fixture', 'Media fixture', 'Illustrating image access',
                    'creator-guidelines-v1', CURRENT_TIMESTAMP)
                """).params(owner, "image-" + owner.toString().substring(0, 8)).update();
        return owner;
    }

    private String bearer(UUID owner) {
        UUID session = UUID.randomUUID();
        jdbc.sql("""
                insert into auth_sessions (id, user_id, family_id, created_at, expires_at, last_activity_at)
                values (?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + interval '1 hour', CURRENT_TIMESTAMP)
                """).params(session, owner, session).update();
        return "Bearer " + accessTokens.issue(owner, session, Set.of(GlobalRole.USER), Instant.now());
    }

    private <T extends AbstractMockHttpServletRequestBuilder<T>> T csrf(T request) throws Exception {
        var result = mvc.perform(get("/api/v1/auth/csrf")).andExpect(status().isOk()).andReturn();
        String pair = result.getResponse().getHeader(SET_COOKIE).split(";", 2)[0];
        String token = json.readTree(result.getResponse().getContentAsByteArray()).get("token").asString();
        return request.cookie(new Cookie("CH-API-XSRF", pair.substring("CH-API-XSRF=".length())))
                .header("X-XSRF-TOKEN", token);
    }

    private void visibility(UUID owner, String value) {
        jdbc.sql("update user_profiles set visibility = ? where user_id = ?").params(value, owner).update();
    }

    private static UUID id(String url) {
        return UUID.fromString(url.substring(url.lastIndexOf('/') + 1));
    }

    private static String endpoint() {
        return "http://" + STORAGE.getHost() + ":" + STORAGE.getMappedPort(8333);
    }

    private static long objectCount() throws Exception {
        try (var client = MinioClient.builder().endpoint(endpoint()).credentials(ACCESS_KEY, SECRET_KEY).build()) {
            long count = 0;
            for (var item : client.listObjects(ListObjectsArgs.builder().bucket(BUCKET).region("us-east-1").recursive(true).build())) {
                item.get();
                count++;
            }
            return count;
        }
    }
}
