package com.creatorhub.medialibrary;

import java.time.Instant;
import java.util.UUID;

public record LibraryAsset(Metadata metadata, String storageKey, String thumbnailKey, Long thumbnailSize) {
    public enum Category { IMAGE, VIDEO, AUDIO, DOCUMENT }

    public record Metadata(UUID id, Category category, String displayName, String contentType, long sizeBytes,
                           Integer width, Integer height, boolean hasThumbnail, Instant createdAt, Instant updatedAt) {}
}
