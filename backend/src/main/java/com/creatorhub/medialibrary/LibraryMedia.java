package com.creatorhub.medialibrary;

import java.io.IOException;
import java.io.InputStream;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.creatorhub.auth.AuthSessions;
import com.creatorhub.creator.CreatorProfileAccess;
import com.creatorhub.media.MediaStorage;
import com.creatorhub.medialibrary.LibraryAsset.Category;
import com.creatorhub.shared.profile.PlainText;
import com.creatorhub.user.GlobalRole;
import com.creatorhub.user.UserAccounts;
import com.creatorhub.user.UserStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class LibraryMedia {
    private static final Logger LOG = LoggerFactory.getLogger(LibraryMedia.class);
    private final LibraryStore store;
    private final CreatorProfileAccess creators;
    private final UserAccounts accounts;
    private final AuthSessions sessions;
    private final LibrarySettings settings;
    private final MediaStorage storage;
    private final Clock clock;
    private final TransactionTemplate transaction;

    LibraryMedia(LibraryStore store, CreatorProfileAccess creators, UserAccounts accounts, AuthSessions sessions,
                 LibrarySettings settings, MediaStorage storage, Clock clock, PlatformTransactionManager transactions) {
        this.store = store;
        this.creators = creators;
        this.accounts = accounts;
        this.sessions = sessions;
        this.settings = settings;
        this.storage = storage;
        this.clock = clock;
        this.transaction = new TransactionTemplate(transactions);
    }

    public Optional<LibraryAsset> findReady(UUID creatorId, UUID mediaId) {
        return store.ready(creatorId, mediaId);
    }

    public Map<UUID, LibraryAsset> listReady(UUID creatorId, List<UUID> mediaIds) {
        return store.ready(creatorId, mediaIds);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Page list(Jwt jwt, Category category, String query, int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw LibraryProblems.invalid("Choose a nonnegative page and a page size from 1 to 100.");
        }
        String filter = query == null ? null : PlainText.stripWhitespace(query);
        if (filter != null && (filter.codePointCount(0, filter.length()) > 120 || filter.codePoints().anyMatch(Character::isISOControl))) {
            throw LibraryProblems.invalid("Search with at most 120 characters.");
        }
        UUID creator = creators.owner(jwt);
        return new Page(store.list(creator, category, filter, page, size), page, size, store.count(creator, category, filter));
    }

    Quota quota(Jwt jwt) {
        LibraryStore.Usage usage = store.usage(creators.owner(jwt));
        return new Quota(usage.used(), usage.reserved(), settings.quotaBytes(), available(usage), settings.limits());
    }

    LibraryAsset owned(Jwt jwt, UUID id) {
        return store.ready(creators.owner(jwt), id).orElseThrow(LibraryProblems::missing);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public LibraryAsset owned(MediaDelivery.Identity identity, UUID id) {
        if (identity.userId() == null || !sessions.active(identity.userId(), identity.sessionId())
                || accounts.findById(identity.userId()).filter(account -> account.status() == UserStatus.ACTIVE
                        && account.roles().contains(GlobalRole.CREATOR)).isEmpty()) {
            throw LibraryProblems.missing();
        }
        return store.readyForUser(identity.userId(), id).orElseThrow(LibraryProblems::missing);
    }

    LibraryAsset.Metadata upload(Jwt jwt, Category category, String rawName, String declaredType, long declaredSize,
                                 InputStream input) {
        UUID creator = creators.owner(jwt);
        String filename = displayName(rawName);
        if (filename.lastIndexOf('.') <= 0) {
            throw LibraryProblems.unsupported();
        }
        try (LibraryUpload workspace = new LibraryUpload()) {
            var prepared = workspace.prepare(input, declaredSize, declaredType, filename, category, settings.limit(category));
            UUID id = UUID.randomUUID();
            String key = key(creator, id, "original");
            String thumbnailKey = prepared.thumbnail() == null ? null : key(creator, id, "thumbnail");
            transaction.executeWithoutResult(status -> {
                if (!creators.lockOwner(jwt).equals(creator)) {
                    throw LibraryProblems.missing();
                }
                long total = prepared.size() + (prepared.thumbnailSize() == null ? 0 : prepared.thumbnailSize());
                if (total > available(store.usage(creator))) {
                    throw LibraryProblems.conflict("media_quota_exceeded", "This upload exceeds available creator storage.");
                }
                store.insert(id, creator, UUID.fromString(jwt.getSubject()), category, filename, prepared, key, thumbnailKey, now());
            });
            try {
                writeObjects(id, prepared, key, thumbnailKey);
                return transaction.execute(status -> {
                    if (!creators.lockOwner(jwt).equals(creator) || !store.transition(id, "UPLOADING", "READY", now())) {
                        throw LibraryProblems.missing();
                    }
                    return store.ready(creator, id).orElseThrow(LibraryProblems::missing).metadata();
                });
            } catch (RuntimeException exception) {
                failUpload(id);
                throw exception;
            }
        } catch (IOException exception) {
            throw LibraryProblems.unavailable();
        }
    }

    private void writeObjects(UUID id, LibraryUpload.Prepared prepared, String key, String thumbnailKey) {
        transaction.executeWithoutResult(status -> {
            if (!store.lockPending(id)) {
                throw LibraryProblems.missing();
            }
            storage.put(key, prepared.file(), prepared.size(), prepared.contentType());
            if (thumbnailKey != null) {
                storage.put(thumbnailKey, prepared.thumbnail(), prepared.thumbnailSize(), "image/jpeg");
            }
            store.transition(id, "UPLOADING", "UPLOADING", now());
        });
    }

    private void failUpload(UUID id) {
        try {
            transaction.executeWithoutResult(status -> store.transition(id, "UPLOADING", "FAILED", now()));
            cleanOne(id, Instant.EPOCH, now());
        } catch (RuntimeException exception) {
            LOG.warn("Media upload recovery deferred for asset {}", id);
        }
    }

    @Transactional
    LibraryAsset.Metadata rename(Jwt jwt, UUID id, String filename, Instant expected) {
        UUID creator = creators.lockOwner(jwt);
        store.ready(creator, id).orElseThrow(LibraryProblems::missing);
        if (!store.rename(creator, id, displayName(filename), expected, now())) {
            throw LibraryProblems.conflict("media_version_conflict", "This asset changed. Reload the library before updating it.");
        }
        return store.ready(creator, id).orElseThrow(LibraryProblems::missing).metadata();
    }

    void remove(Jwt jwt, UUID id) {
        transaction.executeWithoutResult(status -> {
            UUID creator = creators.lockOwner(jwt);
            if (store.deleting(creator, id)) {
                return;
            }
            store.ready(creator, id).orElseThrow(LibraryProblems::missing);
            if (store.referenced(id)) {
                throw LibraryProblems.conflict("media_referenced", "Detach this media from its post before deleting it.");
            }
            if (!store.transition(id, "READY", "DELETING", now())) {
                throw LibraryProblems.missing();
            }
        });
        cleanOne(id, Instant.EPOCH, now());
    }

    @Scheduled(initialDelayString = "${creatorhub.library.cleanup-delay:5m}", fixedDelayString = "${creatorhub.library.cleanup-delay:5m}")
    public void cleanup() {
        Instant time = now();
        Instant expired = time.minus(settings.pendingRetention());
        Instant retry = time.minusSeconds(30);
        for (UUID id : store.cleanupCandidates(expired, retry)) {
            try {
                cleanOne(id, expired, retry);
            } catch (RuntimeException exception) {
                LOG.warn("Media cleanup deferred for asset {}", id);
            }
        }
    }

    private void cleanOne(UUID id, Instant expired, Instant retryBefore) {
        transaction.executeWithoutResult(status -> store.lockCleanup(id, expired, retryBefore).ifPresent(asset -> {
            String original = key(asset.creator(), id, "original");
            String thumb = key(asset.creator(), id, "thumbnail");
            if (!original.equals(asset.key()) || asset.thumbnail() != null && !thumb.equals(asset.thumbnail())) {
                LOG.warn("Media cleanup refused an unexpected namespace for asset {}", id);
                return;
            }
            if (asset.thumbnail() != null) {
                storage.delete(thumb);
            }
            storage.delete(original);
            store.transition(id, asset.status(), "DELETED", now());
        }));
    }

    private long available(LibraryStore.Usage usage) {
        return Math.max(0, settings.quotaBytes() - Math.min(settings.quotaBytes(), usage.used()) - usage.reserved());
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static String key(UUID creator, UUID id, String variant) {
        return "creator-media/" + creator + "/" + id + "/" + variant;
    }

    static String displayName(String raw) {
        if (raw == null || raw.length() > 360) {
            throw LibraryProblems.invalid("Choose a filename between 1 and 180 characters.");
        }
        String value = Normalizer.normalize(PlainText.stripWhitespace(raw), Normalizer.Form.NFC);
        if (value.isBlank() || value.equals(".") || value.equals("..") || value.codePointCount(0, value.length()) > 180
                || value.codePoints().anyMatch(c -> Character.isISOControl(c)
                        || Character.getType(c) == Character.FORMAT || Character.getType(c) == Character.SURROGATE
                        || "/\\:*?\"<>|".indexOf(c) >= 0)) {
            throw LibraryProblems.invalid("The filename contains unsupported characters.");
        }
        return value;
    }

    record Page(List<LibraryAsset.Metadata> items, int page, int size, long total) {}

    record Quota(long usedBytes, long reservedBytes, long maximumBytes, long availableBytes, Map<Category, Long> limits) {}

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class CleanupConfiguration {}
}
