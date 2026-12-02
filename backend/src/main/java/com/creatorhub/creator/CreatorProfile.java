package com.creatorhub.creator;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.creatorhub.creator.CreatorResponses.Category;

record CreatorProfile(UUID id, String slug, String displayName, String tagline, String about, UUID avatarId,
                      UUID coverId, PublicationStatus publicationStatus, Instant publishedAt,
                      Instant createdAt, Instant updatedAt) {

    CreatorProfile edit(CreatorInputs.Patch patch, Instant now) {
        String slug = Objects.requireNonNullElse(patch.slug(), this.slug);
        if (publishedAt != null && !this.slug.equals(slug)) {
            throw CreatorProblems.conflict("creator_slug_locked", "The creator slug cannot change after first publication.");
        }
        return new CreatorProfile(id, slug, Objects.requireNonNullElse(patch.displayName(), displayName),
                patch.tagline().apply(tagline), patch.about().apply(about), avatarId, coverId, publicationStatus,
                publishedAt, createdAt, now);
    }

    List<String> missingFields(List<Category> categories) {
        List<String> missing = new ArrayList<>();
        if (tagline == null || tagline.isBlank()) {
            missing.add("tagline");
        }
        if (about == null || about.isBlank()) {
            missing.add("about");
        }
        if (categories.isEmpty()) {
            missing.add("categorySlugs");
        }
        return List.copyOf(missing);
    }

    void requireReady(List<Category> categories) {
        if (!missingFields(categories).isEmpty()) {
            throw CreatorProblems.conflict("creator_not_ready", "Add a tagline, an about section and an active category before publishing.");
        }
    }

    enum PublicationStatus { DRAFT, PUBLISHED, UNPUBLISHED }
}
