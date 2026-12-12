package com.creatorhub.post;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/** Read-only publication and audience decisions for the engagement module. */
@Component
public class PostEngagement {
    private final PostService posts;

    PostEngagement(PostService posts) {
        this.posts = posts;
    }

    public Map<UUID, PostEngagementAccess> engagementPosts(Jwt jwt, Collection<UUID> ids) {
        return posts.engagementPosts(jwt, ids);
    }

    /** Evaluate an internally resolved recipient against current publication and audience rules. */
    public Map<UUID, PostEngagementAccess> notificationPosts(UUID recipient, Collection<UUID> ids) {
        return posts.notificationPosts(recipient, ids);
    }

    public UUID requireEngagementViewer(Jwt jwt) {
        return posts.requireEngagementViewer(jwt);
    }
}
