package com.creatorhub.creator;

import static com.creatorhub.shared.profile.PlainText.stripWhitespace;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.StreamSupport;

import com.creatorhub.shared.profile.SocialLinks;
import com.creatorhub.shared.profile.SocialLinks.Link;
import tools.jackson.databind.JsonNode;

final class CreatorInputs {

    static final String RULES_VERSION = "creator-guidelines-v1";
    private static final Set<String> ONBOARDING_FIELDS =
            Set.of("slug", "displayName", "tagline", "about", "categorySlugs", "acceptRules", "rulesVersion");
    private static final Set<String> PATCH_FIELDS =
            Set.of("slug", "displayName", "tagline", "about", "categorySlugs", "socialLinks");
    private static final Set<String> RESERVED = Set.of("admin", "moderation", "support", "creatorhub", "system", "api",
            "dashboard", "settings", "studio", "discover", "search", "me", "media", "onboarding", "categories", "slug-availability");

    private CreatorInputs() {}

    static Onboarding onboarding(JsonNode node) {
        fields(node, ONBOARDING_FIELDS);
        if (!node.path("acceptRules").isBoolean() || !node.path("acceptRules").booleanValue()
                || !node.path("rulesVersion").isString() || !RULES_VERSION.equals(node.path("rulesVersion").stringValue())) {
            throw CreatorProblems.invalid("Accept the current creator guidelines.");
        }
        return new Onboarding(editableSlug(node.get("slug")), requiredText(node.get("displayName"), "displayName", 80),
                requiredText(node.get("tagline"), "tagline", 160), optionalText(node.get("about"), "about", 3_000),
                categories(node.get("categorySlugs")));
    }

    static Patch patch(JsonNode node) {
        fields(node, PATCH_FIELDS);
        return new Patch(node.has("slug") ? editableSlug(node.get("slug")) : null,
                node.has("displayName") ? requiredText(node.get("displayName"), "displayName", 80) : null,
                optionalEdit(node, "tagline", 160), optionalEdit(node, "about", 3_000),
                node.has("categorySlugs") ? categories(node.get("categorySlugs")) : null,
                node.has("socialLinks") ? SocialLinks.parse(node.get("socialLinks")) : null);
    }

    static String publicSlug(String value) {
        String slug = value.toLowerCase(Locale.ROOT);
        if (!isSlug(value) || RESERVED.contains(slug)) {
            throw CreatorProblems.unavailable();
        }
        return slug;
    }

    static String categoryFilter(String value) {
        if (value == null) {
            return null;
        }
        String slug = stripWhitespace(value);
        if (!isSlug(slug)) {
            throw CreatorProblems.invalid("Choose a valid category slug.");
        }
        return slug.toLowerCase(Locale.ROOT);
    }

    static String query(String value) {
        if (value == null) {
            return null;
        }
        String query = stripWhitespace(value);
        if (query.codePointCount(0, query.length()) < 2) {
            throw CreatorProblems.invalid("Search must contain between 2 and 100 characters.");
        }
        return checkedText(query, "Search", 100, false);
    }

    static void page(int page, int size) {
        if (page < 0 || size < 1 || size > 50) {
            throw CreatorProblems.invalid("Use a nonnegative page and a page size between 1 and 50.");
        }
    }

    private static void fields(JsonNode node, Set<String> allowed) {
        if (node == null || !node.isObject() || !allowed.containsAll(node.propertyNames())) {
            throw CreatorProblems.invalid("Use only supported creator fields.");
        }
    }

    private static String editableSlug(JsonNode node) {
        String input = requiredText(node, "slug", 50);
        String slug = input.toLowerCase(Locale.ROOT);
        if (!isSlug(input) || RESERVED.contains(slug)) {
            throw CreatorProblems.invalid("Use 3 to 50 ASCII letters, numbers or single hyphens and choose a non-reserved slug.");
        }
        return slug;
    }

    private static boolean isSlug(String slug) {
        return slug.length() >= 3 && slug.length() <= 50 && slug.matches("[A-Za-z0-9]+(?:-[A-Za-z0-9]+)*");
    }

    private static List<String> categories(JsonNode node) {
        if (node == null || !node.isArray() || node.size() < 1 || node.size() > 3) {
            throw CreatorProblems.invalid("Choose one to three active categories.");
        }
        List<String> slugs = StreamSupport.stream(node.spliterator(), false).map(value ->
                categoryFilter(requiredText(value, "Category", 50))).toList();
        if (new HashSet<>(slugs).size() != slugs.size()) {
            throw CreatorProblems.invalid("Choose distinct categories.");
        }
        return slugs;
    }

    private static String requiredText(JsonNode node, String field, int maximum) {
        String value = text(node, field, maximum);
        if (value.isEmpty()) {
            throw CreatorProblems.invalid(field + " is required.");
        }
        return value;
    }

    private static OptionalEdit optionalEdit(JsonNode node, String field, int maximum) {
        return new OptionalEdit(node.has(field), optionalText(node.get(field), field, maximum));
    }

    private static String optionalText(JsonNode node, String field, int maximum) {
        if (node == null || node.isNull()) {
            return null;
        }
        String value = text(node, field, maximum);
        return value.isEmpty() ? null : value;
    }

    private static String text(JsonNode node, String field, int maximum) {
        if (node == null || !node.isString()) {
            throw CreatorProblems.invalid(field + " must be text.");
        }
        String value = node.stringValue();
        boolean multiline = "about".equals(field);
        if (multiline) {
            value = value.replace("\r\n", "\n").replace('\r', '\n');
        }
        return checkedText(stripWhitespace(value), field, maximum, multiline);
    }

    private static String checkedText(String value, String field, int maximum, boolean multiline) {
        if (value.codePointCount(0, value.length()) > maximum || value.codePoints().anyMatch(code ->
                code >= Character.MIN_SURROGATE && code <= Character.MAX_SURROGATE
                        || Character.isISOControl(code) && !(multiline && (code == '\n' || code == '\t')))) {
            throw CreatorProblems.invalid(field + " is too long or contains unsupported characters.");
        }
        return value;
    }

    record Onboarding(String slug, String displayName, String tagline, String about, List<String> categorySlugs) {}

    record Patch(String slug, String displayName, OptionalEdit tagline, OptionalEdit about,
                 List<String> categorySlugs, List<Link> socialLinks) {}

    record OptionalEdit(boolean present, String value) {
        String apply(String current) {
            return present ? value : current;
        }
    }
}
