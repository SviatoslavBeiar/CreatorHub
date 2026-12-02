package com.creatorhub.creator;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.creatorhub.shared.profile.SocialLinks.Link;

final class CreatorResponses {

    private CreatorResponses() {}

    record Category(UUID id, String slug, String name, String description) {}

    record CreatorSummary(UUID id, String slug, String displayName, String tagline, String avatarUrl, String coverUrl,
                          List<Category> categories, long followerCount, Instant publishedAt) {

        static CreatorSummary from(CreatorProfile profile, List<Category> categories, long count) {
            return new CreatorSummary(profile.id(), profile.slug(), profile.displayName(), profile.tagline(),
                    CreatorVisibility.mediaUrl(profile.avatarId()), CreatorVisibility.mediaUrl(profile.coverId()),
                    List.copyOf(categories), count, profile.publishedAt());
        }
    }

    record PublicCreator(UUID id, String slug, String displayName, String tagline, String avatarUrl, String coverUrl,
                         List<Category> categories, long followerCount, Instant publishedAt, String about,
                         List<Link> socialLinks, boolean following) {

        static PublicCreator from(CreatorProfile profile, List<Category> categories, long count, List<Link> links,
                                  boolean following) {
            return new PublicCreator(profile.id(), profile.slug(), profile.displayName(), profile.tagline(),
                    CreatorVisibility.mediaUrl(profile.avatarId()), CreatorVisibility.mediaUrl(profile.coverId()),
                    List.copyOf(categories), count, profile.publishedAt(), profile.about(), List.copyOf(links), following);
        }
    }

    record OwnerCreator(UUID id, String slug, String displayName, String tagline, String avatarUrl, String coverUrl,
                        List<Category> categories, long followerCount, Instant publishedAt, String about,
                        List<Link> socialLinks, CreatorProfile.PublicationStatus publicationStatus,
                        List<String> missingFields, Instant createdAt, Instant updatedAt) {

        static OwnerCreator from(CreatorProfile profile, List<Category> categories, long count, List<Link> links) {
            return new OwnerCreator(profile.id(), profile.slug(), profile.displayName(), profile.tagline(),
                    CreatorVisibility.mediaUrl(profile.avatarId()), CreatorVisibility.mediaUrl(profile.coverId()),
                    List.copyOf(categories), count, profile.publishedAt(), profile.about(), List.copyOf(links),
                    profile.publicationStatus(), profile.missingFields(categories), profile.createdAt(), profile.updatedAt());
        }
    }

    record Overview(CreatorProfile.PublicationStatus publicationStatus, Instant publishedAt, long followerCount,
                    List<String> missingFields) {}

    record OnboardingStatus(String state, String rulesVersion) {}

    record Page(List<CreatorSummary> items, int page, int size, long total) {
        Page { items = List.copyOf(items); }
    }
}
