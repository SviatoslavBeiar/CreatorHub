package com.creatorhub.medialibrary;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.creatorhub.auth.security.AuthSettings;
import com.creatorhub.media.MediaStorage;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRange;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

@Component
@EnableConfigurationProperties(LibrarySettings.class)
public class MediaDelivery {
    private static final String COOKIE = "CH-MEDIA";
    private static final String ALGORITHM = "HmacSHA256";
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private final SecretKeySpec key;
    private final MediaStorage storage;
    private final Clock clock;
    private final AuthSettings auth;
    private final LibrarySettings settings;

    MediaDelivery(MediaStorage storage, Clock clock, AuthSettings auth, LibrarySettings settings) {
        this.storage = storage;
        this.clock = clock;
        this.auth = auth;
        this.settings = settings;
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        this.key = new SecretKeySpec(secret, ALGORITHM);
    }

    public record Grant(String url, Instant expiresAt) {}

    public record Identity(UUID userId, UUID sessionId) {}

    public Grant issue(String path, UUID userId, UUID sessionId, HttpServletResponse response) {
        if ((userId == null) != (sessionId == null) || !path.startsWith("/api/v1/") || path.length() > 350
                || path.chars().anyMatch(character -> character <= 32 || character == ';' || character == '?')) {
            throw new IllegalArgumentException("Invalid media delivery scope.");
        }
        Instant expiry = Instant.ofEpochSecond(clock.instant().plus(settings.deliveryTtl()).getEpochSecond());
        String data = expiry.getEpochSecond() + "." + (userId == null ? "-.-" : userId + "." + sessionId);
        String value = data + "." + ENCODER.encodeToString(signature(path, data));
        response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(COOKIE, value).httpOnly(true)
                .secure(auth.secureCookies()).sameSite("Strict").path(path).maxAge(settings.deliveryTtl())
                .build().toString());
        response.setHeader(HttpHeaders.CACHE_CONTROL, "private, no-store");
        return new Grant(path, expiry);
    }

    public Identity identity(String path, HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (!path.equals(request.getRequestURI()) || cookies == null) {
            throw LibraryProblems.missing();
        }
        for (Cookie cookie : cookies) {
            if (COOKIE.equals(cookie.getName())) {
                Identity identity = parse(path, cookie.getValue());
                if (identity != null) {
                    return identity;
                }
            }
        }
        throw LibraryProblems.missing();
    }

    private Identity parse(String path, String value) {
        if (value == null || value.length() > 140) {
            return null;
        }
        try {
            String[] parts = value.split("\\.", -1);
            if (parts.length != 4) {
                return null;
            }
            String data = value.substring(0, value.lastIndexOf('.'));
            if (!MessageDigest.isEqual(signature(path, data), Base64.getUrlDecoder().decode(parts[3]))
                    || clock.instant().getEpochSecond() >= Long.parseLong(parts[0])) {
                return null;
            }
            if ("-".equals(parts[1]) && "-".equals(parts[2])) {
                return new Identity(null, null);
            }
            return new Identity(UUID.fromString(parts[1]), UUID.fromString(parts[2]));
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private byte[] signature(String path, String data) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(key);
            return mac.doFinal((path + "\n" + data).getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Media grant signing is unavailable.", exception);
        }
    }

    public void deliver(LibraryAsset asset, boolean thumbnail, HttpServletRequest request,
                        HttpServletResponse response) throws IOException {
        long length = thumbnail ? thumbnailSize(asset) : asset.metadata().sizeBytes();
        String objectKey = thumbnail ? asset.thumbnailKey() : asset.storageKey();
        response.setHeader(HttpHeaders.CACHE_CONTROL, "private, no-store");
        response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes");
        response.setHeader("X-Content-Type-Options", "nosniff");
        ByteRange range;
        try {
            range = range(request.getHeader(HttpHeaders.RANGE), length);
        } catch (IllegalArgumentException exception) {
            response.setStatus(HttpServletResponse.SC_REQUESTED_RANGE_NOT_SATISFIABLE);
            response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes */" + length);
            return;
        }
        var metadata = asset.metadata();
        ContentDisposition.Builder disposition = metadata.category() == LibraryAsset.Category.DOCUMENT
                ? ContentDisposition.attachment() : ContentDisposition.inline();
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                disposition.filename(metadata.displayName(), StandardCharsets.UTF_8).build().toString());
        response.setContentType(thumbnail ? "image/jpeg" : metadata.contentType());
        response.setContentLengthLong(range.length());
        if (range.partial()) {
            response.setStatus(HttpServletResponse.SC_PARTIAL_CONTENT);
            response.setHeader(HttpHeaders.CONTENT_RANGE,
                    "bytes " + range.first() + "-" + range.last() + "/" + length);
        }
        if ("HEAD".equals(request.getMethod())) {
            return;
        }
        try (var input = storage.open(objectKey, range.first(), range.length())) {
            input.transferTo(response.getOutputStream());
        } catch (IOException exception) {
            if (!response.isCommitted()) {
                response.reset();
                throw LibraryProblems.unavailable();
            }
            throw exception;
        } catch (com.creatorhub.shared.exception.ApiProblem exception) {
            if (!response.isCommitted()) {
                response.reset();
            }
            throw exception;
        }
    }

    private static long thumbnailSize(LibraryAsset asset) {
        if (asset.thumbnailKey() == null || asset.thumbnailSize() == null) {
            throw LibraryProblems.missing();
        }
        return asset.thumbnailSize();
    }

    private static ByteRange range(String value, long length) {
        if (value == null) {
            return new ByteRange(0, length - 1, false);
        }
        if (value.length() > 100 || value.indexOf(',') != -1) {
            throw new IllegalArgumentException("Invalid byte range");
        }
        List<HttpRange> parsed = HttpRange.parseRanges(value);
        if (parsed.size() != 1) {
            throw new IllegalArgumentException("Invalid byte range");
        }
        HttpRange range = parsed.getFirst();
        long first = range.getRangeStart(length);
        long last = range.getRangeEnd(length);
        if (first < 0 || first >= length || last < first || last >= length) {
            throw new IllegalArgumentException("Unsatisfiable byte range");
        }
        return new ByteRange(first, last, true);
    }

    private record ByteRange(long first, long last, boolean partial) {
        long length() {
            return last - first + 1;
        }
    }
}
