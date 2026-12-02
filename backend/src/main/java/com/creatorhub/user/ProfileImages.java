package com.creatorhub.user;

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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ProfileImages {
    private final UserAccounts accounts;
    private final ProfileMedia media;
    private final JdbcClient jdbc;
    private final Clock clock;

    ProfileImages(UserAccounts accounts, ProfileMedia media, JdbcClient jdbc, Clock clock) {
        this.accounts = accounts;
        this.media = media;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional
    public UUID replace(UUID owner, Purpose purpose, Prepared image) {
        lockActive(owner);
        UUID replacement = media.create(owner, purpose, image);
        swap(owner, purpose, replacement);
        return replacement;
    }

    @Transactional
    public void remove(UUID owner, Purpose purpose) {
        lockActive(owner);
        swap(owner, purpose, null);
    }

    private void lockActive(UUID owner) {
        accounts.lock(owner).filter(account -> account.status() == UserStatus.ACTIVE)
                .orElseThrow(() -> new ApiProblem(HttpStatus.UNAUTHORIZED, "invalid_session", "An active account is required."));
    }

    private void swap(UUID owner, Purpose purpose, UUID replacement) {
        String column = purpose == Purpose.USER_AVATAR ? "avatar_id" : "cover_id";
        var old = jdbc.sql("select " + column + " from user_profiles where user_id = :owner")
                .param("owner", owner).query(UUID.class).optional();
        if (replacement == null && old.isEmpty()) {
            return;
        }
        int updated = jdbc.sql("update user_profiles set " + column + " = :image, updated_at = GREATEST(updated_at, :now) "
                        + "where user_id = :owner")
                .param("image", replacement, Types.OTHER).param("owner", owner)
                .param("now", clock.instant().atOffset(ZoneOffset.UTC)).update();
        if (updated != 1) {
            throw unavailable();
        }
        old.ifPresent(id -> media.discardDetached(owner, id));
    }

    public byte[] image(UUID asset, UUID viewer) {
        var stored = jdbc.sql("""
                select m.storage_key, m.file_size
                from media_assets m
                join users u on u.id = m.owner_id
                join user_profiles p on p.user_id = u.id
                where m.id = :asset and m.status = 'READY'
                  and ((m.purpose = 'USER_AVATAR' and p.avatar_id = m.id)
                       or (m.purpose = 'USER_COVER' and p.cover_id = m.id))
                  and (
                """ + ProfileAccess.ACTIVE_ACCOUNT + """
                  ) and (p.user_id = :viewer or (
                """ + ProfileAccess.VISIBLE_PROFILE + "))")
                .param("asset", asset).param("viewer", viewer, Types.OTHER)
                .param("now", clock.instant().atOffset(ZoneOffset.UTC)).param("registered", viewer != null)
                .query((row, number) -> new StoredImage(row.getString("storage_key"), row.getInt("file_size")))
                .optional().orElseThrow(ProfileImages::unavailable);
        return media.read(stored.key(), stored.size());
    }

    private static ApiProblem unavailable() {
        return new ApiProblem(HttpStatus.NOT_FOUND, "profile_not_found", "The requested profile image is unavailable.");
    }

    private record StoredImage(String key, int size) {}
}
