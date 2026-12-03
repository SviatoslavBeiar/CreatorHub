package com.creatorhub.media;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import com.creatorhub.shared.exception.ApiProblem;
import io.minio.GetObjectArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.UploadObjectArgs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
@EnableConfigurationProperties(MediaSettings.class)
class S3MediaStorage implements MediaStorage {
    private static final Logger LOG = LoggerFactory.getLogger(S3MediaStorage.class);
    private final MinioClient client;
    private final MediaSettings settings;
    private static final long MIN_PART_SIZE = 5L * 1024 * 1024;

    S3MediaStorage(MediaSettings settings, Environment environment) {
        this.settings = settings;
        var endpoint = settings.endpoint();
        boolean production = environment.acceptsProfiles(Profiles.of("prod"));
        boolean hasCredentials = StringUtils.hasText(settings.accessKey()) && StringUtils.hasText(settings.secretKey());
        if (endpoint.getHost() == null || endpoint.getUserInfo() != null || endpoint.getQuery() != null
                || endpoint.getFragment() != null || !("http".equals(endpoint.getScheme()) || "https".equals(endpoint.getScheme()))
                || production && (!hasCredentials || !"https".equals(endpoint.getScheme()))) {
            throw new IllegalStateException("Profile storage requires a valid HTTP(S) endpoint and explicit HTTPS credentials in production.");
        }
        client = hasCredentials
                ? MinioClient.builder().endpoint(endpoint.toString()).credentials(settings.accessKey(), settings.secretKey()).build()
                : null;
        if (client != null) {
            client.setTimeout(3000, 5000, 5000);
        }
    }

    @Override
    public void put(String key, byte[] image) {
        try {
            activeClient().putObject(PutObjectArgs.builder().bucket(settings.bucket()).region(settings.region())
                    .object(key).contentType("image/jpeg").stream(new ByteArrayInputStream(image), (long) image.length, -1L).build());
        } catch (Exception exception) {
            throw storageFailure(exception);
        }
    }

    @Override
    public byte[] read(String key, int expectedSize) {
        try (var input = activeClient().getObject(GetObjectArgs.builder().bucket(settings.bucket()).region(settings.region())
                .object(key).build())) {
            byte[] image = input.readNBytes(expectedSize + 1);
            if (image.length != expectedSize) {
                throw new IOException("Unexpected stored image size.");
            }
            return image;
        } catch (Exception exception) {
            throw storageFailure(exception);
        }
    }

    @Override
    public void put(String key, Path file, long size, String contentType) {
        try {
            if (Files.size(file) != size) {
                throw new IOException("Unexpected upload file size.");
            }
            // The file-backed single PUT streams from disk and leaves no incomplete multipart parts.
            activeClient().uploadObject(UploadObjectArgs.builder().bucket(settings.bucket()).region(settings.region())
                    .object(key).contentType(contentType).filename(file.toString(), Math.max(size, MIN_PART_SIZE)).build());
        } catch (Exception exception) {
            throw storageFailure(exception);
        }
    }

    @Override
    public InputStream open(String key, long offset, long length) {
        try {
            var input = activeClient().getObject(GetObjectArgs.builder().bucket(settings.bucket())
                    .region(settings.region()).object(key).offset(offset).length(length).build());
            try {
                if (!Long.toString(length).equals(input.headers().get("Content-Length"))) {
                    throw new IOException("Unexpected stored object length.");
                }
                return input;
            } catch (Exception exception) {
                input.close();
                throw exception;
            }
        } catch (Exception exception) {
            throw storageFailure(exception);
        }
    }

    @Override
    public void delete(String key) {
        try {
            activeClient().removeObject(RemoveObjectArgs.builder().bucket(settings.bucket()).region(settings.region())
                    .object(key).build());
        } catch (Exception exception) {
            throw storageFailure(exception);
        }
    }

    private MinioClient activeClient() {
        if (client == null) {
            throw unavailable();
        }
        return client;
    }

    private static ApiProblem storageFailure(Exception exception) {
        if (exception instanceof ApiProblem problem) {
            return problem;
        }
        LOG.warn("Object storage operation failed ({})", exception.getClass().getSimpleName());
        return unavailable();
    }

    private static ApiProblem unavailable() {
        return new ApiProblem(HttpStatus.SERVICE_UNAVAILABLE, "media_unavailable", "Object storage is temporarily unavailable.");
    }
}
