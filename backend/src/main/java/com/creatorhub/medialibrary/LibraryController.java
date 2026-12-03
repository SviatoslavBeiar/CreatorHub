package com.creatorhub.medialibrary;

import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.UUID;

import com.creatorhub.medialibrary.LibraryAsset.Category;
import com.creatorhub.medialibrary.LibraryAsset.Metadata;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping(LibraryController.PATH)
class LibraryController {
    static final String PATH = "/api/v1/creators/me/media";
    private final LibraryMedia library;
    private final MediaDelivery delivery;

    LibraryController(LibraryMedia library, MediaDelivery delivery) {
        this.library = library;
        this.delivery = delivery;
    }

    @GetMapping
    LibraryMedia.Page list(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) Category category,
                           @RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page,
                           @RequestParam(defaultValue = "20") int size) {
        return library.list(jwt, category, q, page, size);
    }

    @GetMapping("/quota")
    LibraryMedia.Quota quota(@AuthenticationPrincipal Jwt jwt) {
        return library.quota(jwt);
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    Metadata upload(@AuthenticationPrincipal Jwt jwt, @RequestParam Category category,
                    @RequestPart MultipartFile file) throws IOException {
        try (var input = file.getInputStream()) {
            return library.upload(jwt, category, file.getOriginalFilename(), file.getContentType(), file.getSize(), input);
        }
    }

    @GetMapping("/{mediaId}")
    Metadata detail(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID mediaId) {
        return library.owned(jwt, mediaId).metadata();
    }

    @PatchMapping(path = "/{mediaId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    Metadata rename(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID mediaId, @RequestBody JsonNode edit) {
        if (!edit.isObject() || !edit.propertyNames().equals(Set.of("displayName", "updatedAt"))
                || !edit.path("displayName").isString() || !edit.path("updatedAt").isString()) {
            throw LibraryProblems.invalid("Send the display name and its last observed update time.");
        }
        try {
            return library.rename(jwt, mediaId, edit.get("displayName").stringValue(),
                    Instant.parse(edit.get("updatedAt").stringValue()));
        } catch (DateTimeParseException exception) {
            throw LibraryProblems.invalid("Send a valid update timestamp.");
        }
    }

    @DeleteMapping("/{mediaId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID mediaId) {
        library.remove(jwt, mediaId);
    }

    @GetMapping("/{mediaId}/access")
    MediaDelivery.Grant access(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID mediaId,
                               @RequestParam(defaultValue = "original") String variant, HttpServletResponse response) {
        boolean thumbnail = switch (variant) {
            case "original" -> false;
            case "thumbnail" -> true;
            default -> throw LibraryProblems.invalid("Choose the original or thumbnail variant.");
        };
        LibraryAsset asset = library.owned(jwt, mediaId);
        if (thumbnail && !asset.metadata().hasThumbnail()) {
            throw LibraryProblems.missing();
        }
        return delivery.issue(contentPath(mediaId, thumbnail), UUID.fromString(jwt.getSubject()),
                UUID.fromString(jwt.getClaimAsString("sid")), response);
    }

    @GetMapping({"/{mediaId}/content", "/{mediaId}/thumbnail"})
    void content(@PathVariable UUID mediaId, HttpServletRequest request, HttpServletResponse response) throws IOException {
        boolean thumbnail = request.getRequestURI().endsWith("/thumbnail");
        var recipient = delivery.identity(contentPath(mediaId, thumbnail), request);
        delivery.deliver(library.owned(recipient, mediaId), thumbnail, request, response);
    }

    private static String contentPath(UUID id, boolean thumbnail) {
        return PATH + "/" + id + (thumbnail ? "/thumbnail" : "/content");
    }
}
