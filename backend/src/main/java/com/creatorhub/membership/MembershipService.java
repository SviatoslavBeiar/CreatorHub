package com.creatorhub.membership;

import static com.creatorhub.membership.MembershipModels.conflict;
import static com.creatorhub.membership.MembershipModels.invalid;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import com.creatorhub.billing.connect.CheckoutDestination;
import com.creatorhub.creator.CreatorProfileAccess;
import com.creatorhub.membership.MembershipInputs.Edit;
import com.creatorhub.membership.MembershipInputs.Offer;
import com.creatorhub.membership.MembershipModels.Currency;
import com.creatorhub.membership.MembershipModels.Interval;
import com.creatorhub.membership.MembershipModels.Offers;
import com.creatorhub.membership.MembershipModels.OwnerTier;
import com.creatorhub.membership.MembershipModels.Price;
import com.creatorhub.membership.MembershipModels.PriceHistory;
import com.creatorhub.membership.MembershipModels.PublicTier;
import com.creatorhub.membership.MembershipModels.PublicTiers;
import com.creatorhub.membership.MembershipModels.Status;
import com.creatorhub.membership.MembershipModels.Tier;
import com.creatorhub.membership.MembershipModels.Workspace;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@PreAuthorize("hasRole('CREATOR')")
class MembershipService {
    private static final Offers NO_OFFERS = new Offers(null, null);

    private final CreatorProfileAccess access;
    private final MembershipStorage storage;
    private final CheckoutDestination checkout;
    private final Clock clock;
    private final long maxAmount;

    MembershipService(CreatorProfileAccess access, MembershipStorage storage, CheckoutDestination checkout, Clock clock,
                      @Value("${creatorhub.membership.max-amount-minor}") long maxAmount) {
        if (maxAmount < 1 || maxAmount > MembershipModels.HARD_MAX_AMOUNT) {
            throw new IllegalArgumentException("creatorhub.membership.max-amount-minor must be between 1 and 1000000000.");
        }
        this.access = access;
        this.storage = storage;
        this.checkout = checkout;
        this.clock = clock;
        this.maxAmount = maxAmount;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Workspace workspace(Jwt jwt) {
        UUID creator = access.owner(jwt);
        List<Tier> tiers = storage.tiers(creator);
        List<UUID> ids = tiers.stream().map(Tier::id).toList();
        Map<UUID, Offers> offers = storage.offers(ids);
        Map<UUID, List<String>> benefits = storage.benefits(ids);
        return new Workspace(currency(creator), maxAmount, tiers.stream()
                .map(tier -> OwnerTier.from(tier, benefits.getOrDefault(tier.id(), List.of()),
                        offers.getOrDefault(tier.id(), NO_OFFERS))).toList());
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public OwnerTier detail(Jwt jwt, UUID id) {
        return details(tier(access.owner(jwt), id));
    }

    @Transactional
    public OwnerTier create(Jwt jwt, Edit edit) {
        UUID creator = access.lockOwner(jwt);
        if (storage.activeTierIds(creator).size() >= MembershipModels.MAX_TIERS) {
            throw conflict("tier_limit_reached", "Archive or delete a tier before creating another.");
        }
        UUID id = UUID.randomUUID();
        requireAvailableName(creator, id, edit.name());
        Instant now = now();
        storage.insertTier(creator, id, edit.name(), edit.description(), now);
        storage.replaceBenefits(id, edit.benefits(), now);
        return details(tier(creator, id));
    }

    @Transactional
    public OwnerTier update(Jwt jwt, UUID id, Edit edit) {
        UUID creator = access.lockOwner(jwt);
        Tier tier = tier(creator, id);
        tier.requireEditable();
        String name = edit.name() == null ? tier.name() : edit.name();
        String description = edit.description() == null ? tier.description() : edit.description();
        if (tier.status() == Status.PUBLISHED && description.isBlank()) {
            throw conflict("tier_not_ready", "Keep a description on a published tier or withdraw it first.");
        }
        requireAvailableName(creator, id, name);
        Instant now = now();
        storage.editTier(creator, id, name, description, now);
        if (edit.benefits() != null) {
            storage.replaceBenefits(id, edit.benefits(), now);
        }
        return details(tier(creator, id));
    }

    @Transactional
    public void delete(Jwt jwt, UUID id) {
        UUID creator = access.lockOwner(jwt);
        Tier tier = tier(creator, id);
        if (tier.status() != Status.DRAFT || tier.firstPublishedAt() != null || storage.hasPriceHistory(id)) {
            throw conflict("tier_not_deletable", "Only never-published drafts without price history can be deleted.");
        }
        storage.deleteTier(creator, id);
    }

    @Transactional
    public void reorder(Jwt jwt, List<UUID> order) {
        UUID creator = access.lockOwner(jwt);
        List<UUID> eligible = storage.activeTierIds(creator);
        if (eligible.size() != order.size() || !new HashSet<>(eligible).equals(new HashSet<>(order))) {
            throw conflict("tier_order_conflict", "Send every non-archived tier exactly once. Reload the workspace to refresh your list.");
        }
        storage.reorder(creator, order, now());
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PriceHistory prices(Jwt jwt, UUID id) {
        UUID creator = access.owner(jwt);
        return history(creator, tier(creator, id).id());
    }

    @Transactional
    public PriceHistory setPrice(Jwt jwt, UUID id, Interval interval, Offer requested) {
        UUID creator = access.lockOwner(jwt);
        tier(creator, id).requireEditable();
        Currency currency = currency(creator);
        if (currency != null && currency != requested.currency()) {
            throw conflict("membership_currency_locked", "All offers must use the creator's locked membership currency.");
        }
        Price current = offers(id).current(interval);
        if (current != null && current.amountMinor() == requested.amountMinor()) {
            return history(creator, id);
        }
        verifyExpectedPrice(current, requested.expectedCurrentPriceId());
        if (requested.amountMinor() < 1 || requested.amountMinor() > maxAmount) {
            throw invalid("Price must be between 1 and " + maxAmount + " minor currency units.");
        }
        Instant now = now();
        if (currency == null) {
            storage.setCurrency(creator, requested.currency());
        }
        if (current != null) {
            storage.retirePrice(id, current.id(), now);
        }
        storage.createPrice(creator, id, interval, requested.amountMinor(), requested.currency(), now);
        return history(creator, id);
    }

    @Transactional
    public PriceHistory retirePrice(Jwt jwt, UUID id, Interval interval, UUID priceId) {
        UUID creator = access.lockOwner(jwt);
        Tier tier = tier(creator, id);
        tier.requireEditable();
        Offers offers = offers(id);
        Price current = offers.current(interval);
        verifyExpectedPrice(current, priceId);
        if (tier.status() == Status.PUBLISHED && (offers.monthly() == null || offers.yearly() == null)) {
            throw conflict("tier_price_required", "Withdraw this tier before retiring its final current offer.");
        }
        storage.retirePrice(id, priceId, now());
        return history(creator, id);
    }

    @Transactional
    public OwnerTier publish(Jwt jwt, UUID id) {
        UUID creator = access.lockOwner(jwt);
        Tier tier = tier(creator, id);
        if (tier.status() != Status.DRAFT) {
            throw invalidTransition("Only a draft can be published.");
        }
        List<String> missing = MembershipModels.readiness(tier, offers(id));
        if (!missing.isEmpty()) {
            throw conflict("tier_not_ready", String.join(" ", missing));
        }
        storage.changeStatus(creator, id, Status.PUBLISHED, now());
        return details(tier(creator, id));
    }

    @Transactional
    public OwnerTier unpublish(Jwt jwt, UUID id) {
        UUID creator = access.lockOwner(jwt);
        Tier tier = tier(creator, id);
        if (tier.status() != Status.PUBLISHED) {
            throw invalidTransition("Only a published tier can be withdrawn.");
        }
        storage.changeStatus(creator, id, Status.DRAFT, now());
        return details(tier(creator, id));
    }

    @Transactional
    public OwnerTier archive(Jwt jwt, UUID id) {
        UUID creator = access.lockOwner(jwt);
        Tier tier = tier(creator, id);
        if (tier.status() == Status.ARCHIVED) {
            throw invalidTransition("This tier is already archived.");
        }
        if (tier.firstPublishedAt() == null && !storage.hasPriceHistory(id)) {
            throw invalidTransition("Delete this draft if it is no longer needed.");
        }
        Instant now = now();
        storage.changeStatus(creator, id, Status.ARCHIVED, now);
        storage.retireAllPrices(id, now);
        return details(tier(creator, id));
    }

    @PreAuthorize("permitAll()")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PublicTiers publicTiers(String slug) {
        UUID creator = access.publiclyAvailable(slug).orElseThrow(MembershipModels::missingCreator);
        List<Tier> tiers = storage.publicTiers(creator);
        List<UUID> ids = tiers.stream().map(Tier::id).toList();
        Map<UUID, Offers> offers = storage.offers(ids);
        Map<UUID, List<String>> benefits = storage.benefits(ids);
        boolean checkoutReady = !tiers.isEmpty() && checkout.ready(creator);
        return new PublicTiers(tiers.stream().filter(tier -> offers.getOrDefault(tier.id(), NO_OFFERS).available())
                .map(tier -> PublicTier.from(tier, benefits.getOrDefault(tier.id(), List.of()), offers.get(tier.id()), checkoutReady))
                .toList());
    }

    private void requireAvailableName(UUID creator, UUID id, String name) {
        if (storage.nameInUse(creator, id, name)) {
            throw conflict("tier_name_unavailable", "Choose a name that none of your available tiers uses.");
        }
    }

    private static void verifyExpectedPrice(Price current, UUID expected) {
        UUID actual = current == null ? null : current.id();
        if (!Objects.equals(actual, expected)) {
            throw conflict("tier_price_conflict", "This offer changed. Reload the workspace before updating the price.");
        }
    }

    private static RuntimeException invalidTransition(String message) {
        return conflict("tier_invalid_transition", message);
    }

    private OwnerTier details(Tier tier) {
        List<String> benefits = storage.benefits(List.of(tier.id())).getOrDefault(tier.id(), List.of());
        return OwnerTier.from(tier, benefits, offers(tier.id()));
    }

    private Offers offers(UUID id) {
        return storage.offers(List.of(id)).getOrDefault(id, NO_OFFERS);
    }

    private PriceHistory history(UUID creator, UUID tierId) {
        return new PriceHistory(currency(creator), maxAmount, storage.priceHistory(tierId));
    }

    private Currency currency(UUID creator) {
        return storage.currency(creator).orElse(null);
    }

    private Tier tier(UUID creator, UUID id) {
        return storage.tier(creator, id).orElseThrow(MembershipModels::missingTier);
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
