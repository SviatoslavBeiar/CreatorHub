package com.creatorhub.creator;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

@Component
public class CreatorMembershipAccess {
    private final CreatorAccess access;
    private final CreatorStorage storage;
    private final CreatorDiscovery discovery;
    private final Clock clock;

    CreatorMembershipAccess(CreatorAccess access, CreatorStorage storage, CreatorDiscovery discovery, Clock clock) {
        this.access = access;
        this.storage = storage;
        this.discovery = discovery;
        this.clock = clock;
    }

    public UUID lockOwner(Jwt jwt) {
        return resolveOwner(access.lockOwner(jwt));
    }

    public UUID owner(Jwt jwt) {
        return resolveOwner(CreatorAccess.userId(jwt));
    }

    public Optional<UUID> publiclyAvailable(String slug) {
        return discovery.publishedId(CreatorInputs.publicSlug(slug), clock.instant());
    }

    private UUID resolveOwner(UUID userId) {
        return storage.findOwner(userId, clock.instant()).map(CreatorProfile::id)
                .orElseThrow(CreatorProblems::unavailable);
    }
}
