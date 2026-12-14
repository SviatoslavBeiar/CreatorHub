package com.creatorhub.creator;

import java.sql.Types;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.UUID;

import com.creatorhub.media.ProfileMedia;
import com.creatorhub.media.ProfileMedia.Prepared;
import com.creatorhub.media.ProfileMedia.Purpose;
import com.creatorhub.shared.exception.ApiProblem;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class CreatorMedia {
    private final CreatorAccess access;
    private final ProfileMedia media;
    private final JdbcClient jdbc;
    private final Clock clock;

    CreatorMedia(CreatorAccess access, ProfileMedia media, JdbcClient jdbc, Clock clock) {
        this.access = access;
        this.media = media;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional
    public UUID replace(Jwt actor, Purpose purpose, Prepared image) {
        UUID owner = access.lockOwner(actor);
        String column = column(purpose);
        ImageSlot current = slot(owner, column);
        UUID replacement = media.create(owner, purpose, image);
        swap(owner, current, column, replacement);
        return replacement;
    }

    @Transactional
    public void remove(Jwt actor, Purpose purpose) {
        UUID owner = access.lockOwner(actor);
        String column = column(purpose);
        ImageSlot current = slot(owner, column);
        if (current.assetId() != null) {
            swap(owner, current, column, null);
        }
    }

    private ImageSlot slot(UUID owner, String column) {
        return jdbc.sql("select id, " + column + " as asset_id from creator_profiles where user_id = :owner")
                .param("owner", owner)
                .query((row, number) -> new ImageSlot(row.getObject("id", UUID.class), row.getObject("asset_id", UUID.class)))
                .optional().orElseThrow(CreatorMedia::unavailable);
    }

    private void swap(UUID owner, ImageSlot current, String column, UUID replacement) {
        int updated = jdbc.sql("update creator_profiles set " + column + " = :image, updated_at = GREATEST(updated_at, :now) "
                        + "where id = :id and user_id = :owner")
                .param("image", replacement, Types.OTHER).param("id", current.creatorId()).param("owner", owner)
                .param("now", clock.instant().atOffset(ZoneOffset.UTC)).update();
        if (updated != 1) {
            throw unavailable();
        }
        if (current.assetId() != null) {
            media.discardDetached(owner, current.assetId());
        }
    }

    public byte[] image(UUID asset, UUID viewer) {
        var stored = jdbc.sql("""
                select m.storage_key, m.file_size
                from media_assets m
                join creator_profiles c on c.user_id = m.owner_id
                join users u on u.id = c.user_id
                where m.id = :asset and m.status = 'READY'
                  and ((m.purpose = 'CREATOR_AVATAR' and c.avatar_media_id = m.id)
                       or (m.purpose = 'CREATOR_COVER' and c.cover_media_id = m.id))
                  and ((c.publication_status = 'PUBLISHED' and c.platform_hidden_at is null) or c.user_id = :viewer)
                  and (
                """ + CreatorVisibility.activeAccount("u") + ")")
                .param("asset", asset).param("viewer", viewer, Types.OTHER)
                .param("now", clock.instant().atOffset(ZoneOffset.UTC))
                .query((row, number) -> new StoredImage(row.getString("storage_key"), row.getInt("file_size")))
                .optional().orElseThrow(CreatorMedia::unavailable);
        return media.read(stored.key(), stored.size());
    }

    private static String column(Purpose purpose) {
        return switch (purpose) {
            case CREATOR_AVATAR -> "avatar_media_id";
            case CREATOR_COVER -> "cover_media_id";
            default -> throw new IllegalArgumentException("Expected a creator image purpose.");
        };
    }

    private static ApiProblem unavailable() {
        return new ApiProblem(HttpStatus.NOT_FOUND, "creator_not_found", "The requested creator profile or image is unavailable.");
    }

    private record ImageSlot(UUID creatorId, UUID assetId) {}
    private record StoredImage(String key, int size) {}
}
