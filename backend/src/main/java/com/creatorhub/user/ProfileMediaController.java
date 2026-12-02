package com.creatorhub.user;

import java.io.IOException;
import java.util.UUID;

import com.creatorhub.media.ProfileMedia;
import com.creatorhub.media.ProfileMedia.Purpose;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/users")
class ProfileMediaController {
    private final ProfileImages images;
    private final ProfileMedia media;

    ProfileMediaController(ProfileImages images, ProfileMedia media) {
        this.images = images;
        this.media = media;
    }

    @PostMapping(value = "/me/avatar", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<ImageLocation> uploadAvatar(@AuthenticationPrincipal Jwt actor, @RequestParam("file") MultipartFile file)
            throws IOException {
        return upload(actor, file, Purpose.USER_AVATAR);
    }

    @PostMapping(value = "/me/cover", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<ImageLocation> uploadCover(@AuthenticationPrincipal Jwt actor, @RequestParam("file") MultipartFile file)
            throws IOException {
        return upload(actor, file, Purpose.USER_COVER);
    }

    @DeleteMapping("/me/avatar")
    ResponseEntity<Void> removeAvatar(@AuthenticationPrincipal Jwt actor) {
        images.remove(UUID.fromString(actor.getSubject()), Purpose.USER_AVATAR);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @DeleteMapping("/me/cover")
    ResponseEntity<Void> removeCover(@AuthenticationPrincipal Jwt actor) {
        images.remove(UUID.fromString(actor.getSubject()), Purpose.USER_COVER);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @GetMapping("/media/{mediaId}")
    ResponseEntity<byte[]> image(@AuthenticationPrincipal Jwt actor, @PathVariable UUID mediaId) {
        UUID viewer = actor == null ? null : UUID.fromString(actor.getSubject());
        byte[] image = images.image(mediaId, viewer);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.IMAGE_JPEG)
                .contentLength(image.length).body(image);
    }

    private ResponseEntity<ImageLocation> upload(Jwt actor, MultipartFile file, Purpose purpose) throws IOException {
        try (var input = file.getInputStream()) {
            var prepared = media.prepare(purpose, input, file.getSize(), file.getContentType());
            UUID id = images.replace(UUID.fromString(actor.getSubject()), purpose, prepared);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new ImageLocation(ProfileAccess.mediaUrl(id)));
        }
    }

    record ImageLocation(String url) {}
}
