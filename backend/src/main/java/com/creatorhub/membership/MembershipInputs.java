package com.creatorhub.membership;

import static com.creatorhub.membership.MembershipModels.invalid;
import static com.creatorhub.shared.profile.PlainText.stripWhitespace;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.creatorhub.membership.MembershipModels.Currency;
import tools.jackson.databind.JsonNode;

final class MembershipInputs {
    private static final Set<String> TIER_FIELDS = Set.of("name", "description", "benefits");
    private static final Set<String> PRICE_FIELDS = Set.of("amountMinor", "currency", "expectedCurrentPriceId");
    private static final Set<String> ORDER_FIELDS = Set.of("tierIds");

    private MembershipInputs() {}

    record Edit(String name, String description, List<String> benefits) {}

    record Offer(long amountMinor, Currency currency, UUID expectedCurrentPriceId) {}

    static Edit create(JsonNode node) {
        Edit edit = edit(node);
        if (edit.name() == null) {
            throw invalid("Tier name is required.");
        }
        return new Edit(edit.name(), edit.description() == null ? "" : edit.description(),
                edit.benefits() == null ? List.of() : edit.benefits());
    }

    static Edit edit(JsonNode node) {
        fields(node, TIER_FIELDS);
        return new Edit(
                node.has("name") ? text(node.get("name"), "Tier name", 80, false, false) : null,
                node.has("description") ? text(node.get("description"), "Description", 300, true, true) : null,
                node.has("benefits") ? benefits(node.get("benefits")) : null);
    }

    static Offer offer(JsonNode node) {
        fields(node, PRICE_FIELDS);
        JsonNode amount = node.path("amountMinor");
        if (!amount.isIntegralNumber() || !amount.canConvertToLong()) {
            throw invalid("Provide the price as an integer in minor currency units.");
        }
        JsonNode currency = node.path("currency");
        if (!currency.isString()) {
            throw invalid("Choose a supported membership currency.");
        }
        Currency selected;
        try {
            selected = Currency.valueOf(currency.stringValue());
        } catch (IllegalArgumentException exception) {
            throw invalid("Choose USD, EUR, PLN or GBP.");
        }
        if (!node.has("expectedCurrentPriceId")) {
            throw invalid("Send the current price ID or null when the interval has no offer.");
        }
        JsonNode expected = node.get("expectedCurrentPriceId");
        return new Offer(amount.longValue(), selected, expected.isNull() ? null : uuid(expected));
    }

    static List<UUID> order(JsonNode node) {
        fields(node, ORDER_FIELDS);
        JsonNode ids = node.path("tierIds");
        if (!ids.isArray() || ids.size() > MembershipModels.MAX_TIERS) {
            throw invalid("Provide a list of up to ten tier IDs.");
        }
        List<UUID> order = new ArrayList<>(ids.size());
        for (JsonNode value : ids) {
            order.add(uuid(value));
        }
        if (new HashSet<>(order).size() != order.size()) {
            throw invalid("Provide each tier ID only once.");
        }
        return List.copyOf(order);
    }

    private static List<String> benefits(JsonNode node) {
        if (!node.isArray() || node.size() > MembershipModels.MAX_BENEFITS) {
            throw invalid("Provide a list of up to ten benefits.");
        }
        List<String> benefits = new ArrayList<>(node.size());
        for (JsonNode value : node) {
            benefits.add(text(value, "Benefit", 200, false, false));
        }
        return List.copyOf(benefits);
    }

    private static String text(JsonNode node, String label, int limit, boolean allowBlank, boolean multiline) {
        if (!node.isString()) {
            throw invalid(label + " must be text.");
        }
        String value = node.stringValue();
        if (multiline) {
            value = value.replace("\r\n", "\n").replace('\r', '\n');
        }
        value = stripWhitespace(value);
        if ((!allowBlank && value.isEmpty()) || value.codePointCount(0, value.length()) > limit
                || value.codePoints().anyMatch(code -> code >= Character.MIN_SURROGATE
                        && code <= Character.MAX_SURROGATE
                        || Character.isISOControl(code) && !(multiline && (code == '\n' || code == '\t')))) {
            throw invalid(label + " must contain " + (allowBlank ? "at most " : "between 1 and ")
                    + limit + " valid characters.");
        }
        return value;
    }

    private static UUID uuid(JsonNode node) {
        if (node.isString()) {
            String value = node.stringValue();
            try {
                UUID uuid = UUID.fromString(value);
                if (uuid.toString().equalsIgnoreCase(value)) {
                    return uuid;
                }
            } catch (IllegalArgumentException ignored) {
                // Report one validation error for all invalid UUID representations.
            }
        }
        throw invalid("Provide a valid UUID.");
    }

    private static void fields(JsonNode node, Set<String> allowed) {
        if (node == null || !node.isObject() || !allowed.containsAll(node.propertyNames())) {
            throw invalid("Use only supported membership fields.");
        }
    }
}
