package com.creatorhub.post;

import static com.creatorhub.post.PostModels.conflict;
import static com.creatorhub.post.PostModels.invalid;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.creatorhub.auth.AuthSessions;
import com.creatorhub.billing.entitlement.PaidMembershipEntitlements;
import com.creatorhub.creator.CreatorProfileAccess;
import com.creatorhub.medialibrary.LibraryAsset;
import com.creatorhub.membership.PublishedMembershipTiers;
import com.creatorhub.post.PostModels.Access;
import com.creatorhub.post.PostModels.Audience;
import com.creatorhub.post.PostModels.Edit;
import com.creatorhub.post.PostModels.OwnerDetail;
import com.creatorhub.post.PostModels.OwnerSummary;
import com.creatorhub.post.PostModels.Page;
import com.creatorhub.post.PostModels.Post;
import com.creatorhub.post.PostModels.PublicDetail;
import com.creatorhub.post.PostModels.PublicRow;
import com.creatorhub.post.PostModels.PublicSummary;
import com.creatorhub.post.PostModels.RequiredTier;
import com.creatorhub.post.PostModels.Status;
import com.creatorhub.post.PostModels.Transition;
import com.creatorhub.post.PostAttachments.AttachmentState;
import com.creatorhub.post.PostStorage.SelectedTier;
import com.creatorhub.shared.exception.ApiProblem;
import com.creatorhub.shared.outbox.DomainOutbox;
import com.creatorhub.shared.outbox.DomainOutbox.Kind;
import com.creatorhub.user.UserAccounts;
import com.creatorhub.user.UserStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

@Service
@PreAuthorize("hasRole('CREATOR')")
class PostService {
    private final CreatorProfileAccess creators;
    private final PublishedMembershipTiers membership;
    private final PaidMembershipEntitlements entitlements;
    private final UserAccounts accounts;
    private final AuthSessions sessions;
    private final PostStorage storage;
    private final PostAttachments attachments;
    private final Clock clock;
    private final DomainOutbox outbox;
    private final int maxPageSize;

    PostService(CreatorProfileAccess creators, PublishedMembershipTiers membership, PaidMembershipEntitlements entitlements, UserAccounts accounts,
                AuthSessions sessions, PostStorage storage, PostAttachments attachments, Clock clock, DomainOutbox outbox,
                @Value("${creatorhub.post.max-page-size:100}") int maxPageSize) {
        if (maxPageSize < 1 || maxPageSize > 100) {
            throw new IllegalArgumentException("creatorhub.post.max-page-size must be between 1 and 100.");
        }
        this.creators = creators;
        this.membership = membership;
        this.entitlements = entitlements;
        this.accounts = accounts;
        this.sessions = sessions;
        this.storage = storage;
        this.attachments = attachments;
        this.clock = clock;
        this.outbox = outbox;
        this.maxPageSize = maxPageSize;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page<OwnerSummary> workspace(Jwt jwt, Status status, int page, Integer requestedSize) {
        int size = pageSize(page, requestedSize);
        UUID creator = owner(jwt);
        List<Post> posts = storage.ownerPosts(creator, status, page, size);
        Map<UUID, List<String>> tags = storage.tags(posts.stream().map(Post::id).toList());
        return new Page<>(posts.stream().map(post -> OwnerSummary.from(post, tags.getOrDefault(post.id(), List.of())))
                .toList(), page, size, storage.ownerCount(creator, status));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public OwnerDetail detail(Jwt jwt, UUID id) {
        UUID creator = owner(jwt);
        return detail(creator, post(creator, id));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AttachmentState attachments(Jwt jwt, UUID id) {
        UUID creator = owner(jwt);
        Post current = post(creator, id);
        return new AttachmentState(current.version(), attachments.list(creator, id));
    }

    @Transactional
    public AttachmentState replaceAttachments(Jwt jwt, UUID id, PostAttachments.Update update) {
        UUID creator = creators.lockOwner(jwt);
        Post current = post(creator, id);
        requireVersion(current, update.version());
        if (current.status() == Status.ARCHIVED) {
            throw conflict("post_not_editable", "Archived posts cannot be edited.");
        }
        Instant now = now();
        attachments.replace(creator, id, update.selections(), now);
        if (!storage.advanceVersion(creator, current, now)) {
            throw versionConflict();
        }
        return new AttachmentState(current.version() + 1, attachments.list(creator, id));
    }

    @Transactional
    public OwnerDetail create(Jwt jwt, Edit edit) {
        UUID creator = creators.lockOwner(jwt);
        UUID id = UUID.randomUUID();
        Audience audience = edit.audience() == null ? Audience.PUBLIC : edit.audience();
        List<UUID> tiers = edit.tierIds() == null ? List.of() : edit.tierIds();
        requireAudience(audience, tiers);
        requireNewTiers(creator, tiers, List.of());
        String slug = edit.slug() == null ? chooseSlug(creator, id, edit.title()) : edit.slug();
        requireSlug(creator, id, slug);
        JsonNode content = edit.content() == null ? RichText.empty() : edit.content();
        storage.insert(creator, id, edit.title(), slug, edit.teaser() == null ? "" : edit.teaser(), audience, content, now());
        if (edit.tags() != null) {
            storage.replaceTags(id, edit.tags());
        }
        if (!tiers.isEmpty()) {
            storage.replaceTiers(creator, id, tiers);
        }
        return detail(creator, post(creator, id));
    }

    @Transactional
    public OwnerDetail edit(Jwt jwt, UUID id, Edit edit) {
        UUID creator = creators.lockOwner(jwt);
        Post current = post(creator, id);
        requireVersion(current, edit.version());
        if (current.status() == Status.ARCHIVED) {
            throw conflict("post_not_editable", "Archived posts cannot be edited.");
        }
        String title = edit.title() == null ? current.title() : edit.title();
        String slug = edit.slug() == null ? current.slug() : edit.slug();
        String teaser = edit.teaser() == null ? current.teaser() : edit.teaser();
        Audience audience = edit.audience() == null ? current.audience() : edit.audience();
        JsonNode content = edit.content() == null ? storage.content(id) : edit.content();
        List<UUID> previous = storage.tiers(id);
        List<UUID> selected = edit.tierIds() == null ? previous : edit.tierIds();
        requireAudience(audience, selected);
        requireNewTiers(creator, selected, previous);
        if (!slug.equals(current.slug())) {
            if (current.firstPublishedAt() != null) {
                throw conflict("post_slug_locked", "The post URL is fixed after first publication.");
            }
            requireSlug(creator, id, slug);
        }
        if (current.status() == Status.PUBLISHED) {
            requireReady(creator, audience, teaser, content, selected);
        }
        if (!storage.edit(creator, current, title, slug, teaser, audience, content, now())) {
            throw versionConflict();
        }
        if (edit.tierIds() != null && (previous.size() != selected.size() || !previous.containsAll(selected))) {
            storage.replaceTiers(creator, id, selected);
        }
        if (edit.tags() != null) {
            storage.replaceTags(id, edit.tags());
        }
        return detail(creator, post(creator, id));
    }

    @Transactional
    public void delete(Jwt jwt, UUID id, long version) {
        UUID creator = creators.lockOwner(jwt);
        Post current = post(creator, id);
        requireVersion(current, version);
        if (current.status() != Status.DRAFT || current.firstPublishedAt() != null) {
            throw conflict("post_not_deletable", "Only never-published drafts can be deleted.");
        }
        if (!storage.delete(creator, current)) {
            throw versionConflict();
        }
    }

    @Transactional
    public OwnerDetail changeLifecycle(Jwt jwt, UUID id, long version, Transition transition) {
        UUID creator = creators.lockOwner(jwt);
        Post current = post(creator, id);
        requireVersion(current, version);
        Status next = switch (transition) {
            case PUBLISH -> {
                if (current.status() != Status.DRAFT && current.status() != Status.UNPUBLISHED) {
                    throw invalidTransition("Only drafts and withdrawn posts can be published.");
                }
                requireReady(creator, current.audience(), current.teaser(), storage.content(id), storage.tiers(id));
                yield Status.PUBLISHED;
            }
            case UNPUBLISH -> {
                if (current.status() != Status.PUBLISHED) {
                    throw invalidTransition("Only a published post can be withdrawn.");
                }
                yield Status.UNPUBLISHED;
            }
            case ARCHIVE -> {
                if (current.status() != Status.PUBLISHED && current.status() != Status.UNPUBLISHED) {
                    throw invalidTransition("Only published and withdrawn posts can be archived.");
                }
                yield Status.ARCHIVED;
            }
        };
        var at = now();
        if (!storage.lifecycle(creator, current, next, at)) {
            throw versionConflict();
        }
        if (next == Status.PUBLISHED && current.firstPublishedAt() == null) {
            outbox.append(Kind.POST_PUBLISHED, id, UUID.fromString(jwt.getSubject()), creator, null, id.toString(), at);
        }
        return detail(creator, post(creator, id));
    }

    @PreAuthorize("permitAll()")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PublicDetail publicPost(Jwt jwt, String creatorSlug, String postSlug) {
        UUID viewer = viewer(jwt);
        UUID creator = publicCreator(creatorSlug);
        Instant at = now();
        PublicRow row = storage.publicPost(creator, viewer, PostInputs.publicSlug(postSlug), at)
                .orElseThrow(PostModels::missing);
        PublicSummary summary = summaries(List.of(row), viewer, at).getFirst();
        return summary.access() == Access.FULL_ACCESS
                ? summary.withContent(storage.content(row.id()), attachments.list(creator, row.id())) : summary;
    }

    @PreAuthorize("permitAll()")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<UUID, PostEngagementAccess> engagementPosts(Jwt jwt, Collection<UUID> ids) {
        return authorizedSummaries(viewer(jwt), ids);
    }

    @PreAuthorize("permitAll()")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<UUID, PostEngagementAccess> notificationPosts(UUID recipient, Collection<UUID> ids) {
        return authorizedSummaries(recipient, ids);
    }

    private Map<UUID, PostEngagementAccess> authorizedSummaries(UUID viewer, Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        Instant at = now();
        List<PublicRow> rows = storage.publicPosts(ids, viewer, at);
        Map<UUID, Set<UUID>> byCreator = paidTiers(rows, viewer, at);
        var tiers = storage.selectedTiers(rows.stream().filter(row -> row.audience() == Audience.SELECTED_TIERS)
                .map(PublicRow::id).toList());
        return rows.stream().collect(Collectors.toUnmodifiableMap(PublicRow::id, row -> {
            boolean fullAccess = access(row, byCreator.getOrDefault(row.creatorId(), Set.of()),
                    tiers.getOrDefault(row.id(), List.of()).stream().map(SelectedTier::id).toList()) == Access.FULL_ACCESS;
            var creator = new PostEngagementAccess.Creator(row.creator().slug(), row.creator().displayName(),
                    row.creator().avatarUrl());
            return new PostEngagementAccess(row.id(), row.slug(), row.title(), row.teaser(), row.audience().name(),
                    row.publishedAt(), creator, fullAccess, row.owner());
        }));
    }

    @PreAuthorize("isAuthenticated()")
    public UUID requireEngagementViewer(Jwt jwt) {
        return viewer(jwt);
    }

    @PreAuthorize("permitAll()")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public LibraryAsset authorizeAttachment(UUID user, UUID session, String creatorSlug, String postSlug, UUID attachment) {
        if (user != null && !eligibleViewer(user, session)) {
            throw PostModels.missing();
        }
        UUID creator = publicCreator(creatorSlug);
        Instant at = now();
        PublicRow row = storage.publicPost(creator, user, PostInputs.publicSlug(postSlug), at)
                .orElseThrow(PostModels::missing);
        Set<UUID> eligibleTiers = paidTiers(List.of(row), user, at).getOrDefault(creator, Set.of());
        List<UUID> selectedTiers = row.audience() == Audience.SELECTED_TIERS && !eligibleTiers.isEmpty()
                ? storage.tiers(row.id()) : List.of();
        if (access(row, eligibleTiers, selectedTiers) != Access.FULL_ACCESS) {
            throw PostModels.missing();
        }
        return attachments.find(creator, row.id(), attachment);
    }

    @PreAuthorize("permitAll()")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page<PublicSummary> timeline(Jwt jwt, String creatorSlug, String inputTag, int page, Integer requestedSize) {
        int size = pageSize(page, requestedSize);
        UUID viewer = viewer(jwt);
        UUID creator = publicCreator(creatorSlug);
        String tag = inputTag == null ? null : PostInputs.tag(inputTag);
        Instant now = now();
        return new Page<>(summaries(storage.timeline(creator, viewer, tag, page, size, now), viewer, now), page, size,
                storage.timelineCount(creator, tag, now));
    }

    @PreAuthorize("isAuthenticated()")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page<PublicSummary> feed(Jwt jwt, int page, Integer requestedSize) {
        int size = pageSize(page, requestedSize);
        UUID viewer = viewer(jwt);
        Instant now = now();
        return new Page<>(summaries(storage.feed(viewer, page, size, now), viewer, now), page, size,
                storage.feedCount(viewer, now));
    }

    private UUID viewer(Jwt jwt) {
        if (jwt == null) {
            return null;
        }
        UUID id = UUID.fromString(jwt.getSubject());
        UUID session = UUID.fromString(jwt.getClaimAsString("sid"));
        if (!eligibleViewer(id, session)) {
            throw new ApiProblem(HttpStatus.UNAUTHORIZED, "invalid_session", "A valid session is required.");
        }
        return id;
    }

    private boolean eligibleViewer(UUID id, UUID session) {
        return session != null && accounts.findById(id)
                .filter(account -> account.status() == UserStatus.ACTIVE).isPresent()
                && sessions.active(id, session);
    }

    private UUID owner(Jwt jwt) {
        viewer(jwt);
        return creators.owner(jwt);
    }

    private UUID publicCreator(String slug) {
        return creators.publiclyAvailable(slug).orElseThrow(PostModels::missingCreator);
    }

    private int pageSize(int page, Integer requestedSize) {
        int size = requestedSize == null ? Math.min(20, maxPageSize) : requestedSize;
        if (page < 0 || size < 1 || size > maxPageSize) {
            throw invalid("Use a nonnegative page and a page size between 1 and " + maxPageSize + ".");
        }
        return size;
    }

    private OwnerDetail detail(UUID creator, Post post) {
        UUID id = post.id();
        JsonNode content = storage.content(id);
        List<UUID> tiers = storage.tiers(id);
        List<String> tags = storage.tags(List.of(id)).getOrDefault(id, List.of());
        List<String> readiness = post.status() == Status.ARCHIVED ? List.of("Archived posts cannot be published.")
                : readiness(creator, post.audience(), post.teaser(), content, tiers);
        return OwnerDetail.from(post, tags, content, tiers, readiness, attachments.list(creator, id));
    }

    private List<PublicSummary> summaries(List<PublicRow> posts, UUID viewer, Instant at) {
        Map<UUID, List<String>> tags = storage.tags(posts.stream().map(PublicRow::id).toList());
        Map<UUID, List<SelectedTier>> selections = storage.selectedTiers(posts.stream()
                .filter(row -> row.audience() == Audience.SELECTED_TIERS).map(PublicRow::id).toList());
        Map<UUID, Set<UUID>> byCreator = paidTiers(posts, viewer, at);
        return posts.stream().map(row -> {
            List<SelectedTier> selected = selections.getOrDefault(row.id(), List.of());
            List<RequiredTier> required = selected.stream().filter(tier -> tier.publicName() != null)
                    .map(tier -> new RequiredTier(tier.id(), tier.publicName())).toList();
            Access access = access(row, byCreator.getOrDefault(row.creatorId(), Set.of()),
                    selected.stream().map(SelectedTier::id).toList());
            return PublicSummary.from(row, tags.getOrDefault(row.id(), List.of()), access, required);
        }).toList();
    }

    private Map<UUID, Set<UUID>> paidTiers(List<PublicRow> posts, UUID viewer, Instant at) {
        if (viewer == null) {
            return Map.of();
        }
        List<UUID> creators = posts.stream().filter(row -> !row.owner())
                .filter(row -> row.audience() == Audience.MEMBERS_ONLY || row.audience() == Audience.SELECTED_TIERS)
                .map(PublicRow::creatorId).distinct().toList();
        return creators.isEmpty() ? Map.of() : entitlements.qualifyingTiers(viewer, creators, at);
    }

    private static Access access(PublicRow row, Set<UUID> eligibleTiers, List<UUID> selectedTiers) {
        if (row.owner()) {
            return Access.FULL_ACCESS;
        }
        return switch (row.audience()) {
            case PUBLIC -> Access.FULL_ACCESS;
            case FOLLOWERS_ONLY -> row.following() ? Access.FULL_ACCESS : Access.LOCKED;
            case MEMBERS_ONLY -> eligibleTiers.isEmpty() ? Access.LOCKED : Access.FULL_ACCESS;
            case SELECTED_TIERS -> selectedTiers.stream().anyMatch(eligibleTiers::contains) ? Access.FULL_ACCESS : Access.LOCKED;
        };
    }

    private Post post(UUID creator, UUID id) {
        return storage.ownerPost(creator, id).orElseThrow(PostModels::missing);
    }

    private String chooseSlug(UUID creator, UUID id, String title) {
        String base = PostInputs.initialSlug(title);
        if (!storage.slugTaken(creator, id, base)) {
            return base;
        }
        String prefix = base.length() > 47 ? base.substring(0, 47).replaceAll("-$", "") : base;
        return prefix + "-" + id.toString().replace("-", "");
    }

    private void requireSlug(UUID creator, UUID id, String slug) {
        if (storage.slugTaken(creator, id, slug)) {
            throw conflict("post_slug_unavailable", "This post slug is unavailable.");
        }
    }

    private static void requireAudience(Audience audience, List<UUID> tiers) {
        if (audience != Audience.SELECTED_TIERS && !tiers.isEmpty()) {
            throw invalid("Select membership tiers only for the selected tiers audience.");
        }
    }

    private void requireNewTiers(UUID creator, List<UUID> selected, List<UUID> previous) {
        List<UUID> added = selected.stream().filter(tier -> !previous.contains(tier)).toList();
        if (!membership.containsAll(creator, added)) {
            throw conflict("post_tier_unavailable", "New selections must be published membership tiers belonging to this creator.");
        }
    }

    private List<String> readiness(UUID creator, Audience audience, String teaser, JsonNode content, List<UUID> selected) {
        List<String> missing = new ArrayList<>();
        if (!RichText.hasText(content)) {
            missing.add("Add content to the post.");
        }
        if (audience != Audience.PUBLIC && teaser.isBlank()) {
            missing.add("Add an explicitly public teaser.");
        }
        if (audience == Audience.SELECTED_TIERS && (selected.isEmpty() || !membership.containsAll(creator, selected))) {
            missing.add("Select at least one currently published membership tier and remove unavailable selections.");
        }
        return List.copyOf(missing);
    }

    private void requireReady(UUID creator, Audience audience, String teaser, JsonNode content, List<UUID> selected) {
        List<String> missing = readiness(creator, audience, teaser, content, selected);
        if (!missing.isEmpty()) {
            throw conflict("post_not_ready", String.join(" ", missing));
        }
    }

    private static void requireVersion(Post current, long version) {
        if (current.version() != PostInputs.version(version) || current.version() == PostInputs.MAX_VERSION) {
            throw versionConflict();
        }
    }

    private static ApiProblem versionConflict() {
        return conflict("post_version_conflict", "This post has changed. Reload it before applying your changes.");
    }

    private static ApiProblem invalidTransition(String detail) {
        return conflict("post_invalid_transition", detail);
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
