package com.creatorhub.creator;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

import com.creatorhub.creator.CreatorResponses.Category;
import com.creatorhub.creator.CreatorResponses.Page;
import com.creatorhub.creator.CreatorResponses.PublicCreator;
import com.creatorhub.shared.outbox.DomainOutbox;
import com.creatorhub.shared.outbox.DomainOutbox.Kind;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class CreatorAudience {

    private final CreatorStorage storage;
    private final CreatorDiscovery discovery;
    private final CreatorAccess access;
    private final Clock clock;
    private final DomainOutbox outbox;

    CreatorAudience(CreatorStorage storage, CreatorDiscovery discovery, CreatorAccess access, Clock clock, DomainOutbox outbox) {
        this.storage = storage;
        this.discovery = discovery;
        this.access = access;
        this.clock = clock;
        this.outbox = outbox;
    }

    public List<Category> categories() {
        return storage.activeCategories();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PublicCreator page(String slug, Jwt viewer) {
        return discovery.publicPage(CreatorInputs.publicSlug(slug), viewer == null ? null : CreatorAccess.userId(viewer),
                clock.instant()).orElseThrow(CreatorProblems::unavailable);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page discover(String query, String category, String sort, int page, int size) {
        CreatorInputs.page(page, size);
        return discovery.list(CreatorInputs.query(query), CreatorInputs.categoryFilter(category), sort,
                null, page, size, clock.instant());
    }

    @PreAuthorize("isAuthenticated()")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page following(Jwt jwt, int page, int size) {
        CreatorInputs.page(page, size);
        return discovery.list(null, null, "recent", CreatorAccess.userId(jwt), page, size, clock.instant());
    }

    @PreAuthorize("isAuthenticated()")
    @Transactional
    public void follow(Jwt jwt, String slug) {
        UUID follower = access.lockActive(jwt).id();
        var at = clock.instant();
        discovery.follow(CreatorInputs.publicSlug(slug), follower, at).ifPresent(creator ->
                outbox.append(Kind.FOLLOW_CREATED, creator, follower, null, null, creator + ":" + follower, at));
    }

    @PreAuthorize("isAuthenticated()")
    @Transactional
    public void unfollow(Jwt jwt, String slug) {
        discovery.unfollow(CreatorInputs.publicSlug(slug), access.lockActive(jwt).id());
    }
}
