package com.creatorhub.media;

import java.io.InputStream;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class ProfileMedia {
    private static final Logger LOG = LoggerFactory.getLogger(ProfileMedia.class);

    private final MediaStorage storage;
    private final JdbcClient jdbc;
    private final ProfileImageDecoder decoder;

    ProfileMedia(MediaStorage storage, JdbcClient jdbc, ProfileImageDecoder decoder) {
        this.storage = storage;
        this.jdbc = jdbc;
        this.decoder = decoder;
    }

    public Prepared prepare(Purpose purpose, InputStream input, long size, String declaredType) {
        return decoder.decode(purpose, input, size, declaredType);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public UUID create(UUID owner, Purpose purpose, Prepared image) {
        UUID id = UUID.randomUUID();
        String key = "profiles/" + id + ".jpg";
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    deleteBestEffort(id, key);
                } else if (status == STATUS_UNKNOWN) {
                    LOG.warn("Verify the database reference for profile image {} before cleaning its object", id);
                }
            }
        });
        storage.put(key, image.bytes());
        jdbc.sql("""
                insert into media_assets (id, owner_id, storage_key, purpose, content_type, file_size, width, height)
                values (:id, :owner, :key, :purpose, 'image/jpeg', :size, :width, :height)
                """).param("id", id).param("owner", owner).param("key", key)
                .param("purpose", purpose.name()).param("size", image.bytes().length)
                .param("width", image.width()).param("height", image.height()).update();
        return id;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void discardDetached(UUID owner, UUID id) {
        jdbc.sql("""
                delete from media_assets m
                where owner_id = :owner and id = :id and purpose <> 'POST_MEDIA'
                and not exists (
                    select 1 from user_profiles p where p.user_id = :owner and (p.avatar_id = m.id or p.cover_id = m.id)
                )
                and not exists (
                    select 1 from creator_profiles c where c.user_id = :owner
                    and (c.avatar_media_id = m.id or c.cover_media_id = m.id)
                )
                returning storage_key
                """).param("owner", owner).param("id", id).query(String.class).optional()
                .ifPresent(key -> TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        deleteBestEffort(id, key);
                    }
                }));
    }

    public byte[] read(String key, int expectedSize) {
        return storage.read(key, expectedSize);
    }

    private void deleteBestEffort(UUID id, String key) {
        try {
            storage.delete(key);
        } catch (RuntimeException exception) {
            LOG.warn("Could not remove the unreferenced profile image object {}", id);
        }
    }

    public enum Purpose {
        USER_AVATAR(true),
        USER_COVER(false),
        CREATOR_AVATAR(true),
        CREATOR_COVER(false);

        private final boolean avatar;

        Purpose(boolean avatar) {
            this.avatar = avatar;
        }

        boolean avatar() {
            return avatar;
        }
    }

    public record Prepared(byte[] bytes, int width, int height) {}
}
