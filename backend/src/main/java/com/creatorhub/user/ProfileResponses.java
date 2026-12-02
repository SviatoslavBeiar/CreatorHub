package com.creatorhub.user;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

final class ProfileResponses {
    private ProfileResponses() {}

    record PrivateProfile(UUID id, String email, String username, String displayName, String bio, String location,
                          ProfileVisibility visibility, String avatarUrl, String coverUrl, List<SocialLink> socialLinks,
                          Instant createdAt, Instant updatedAt) {}

    record PublicProfile(String username, String displayName, String bio, String location, String avatarUrl,
                         String coverUrl, List<SocialLink> socialLinks) {}

    record SearchItem(String username, String displayName, String bio, String avatarUrl) {}

    record SearchPage(List<SearchItem> items, int page, int size, long total) {}

    record SocialLink(Platform platform, String url) {}

    enum Platform {
        WEBSITE, GITHUB, INSTAGRAM, YOUTUBE, TIKTOK, TWITCH, LINKEDIN, X, OTHER
    }
}
