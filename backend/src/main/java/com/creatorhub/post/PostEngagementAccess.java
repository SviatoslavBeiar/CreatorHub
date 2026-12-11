package com.creatorhub.post;

import java.time.Instant;
import java.util.UUID;

/** A discoverable post's teaser and current access decision. */
public record PostEngagementAccess(UUID id, String slug, String title, String teaser, String audience,
                                   Instant publishedAt, Creator creator, boolean fullAccess, boolean owner) {
    public record Creator(String slug, String displayName, String avatarUrl) {}
}
