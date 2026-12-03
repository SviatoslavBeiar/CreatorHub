package com.creatorhub.post;

import static com.creatorhub.post.PostModels.invalid;
import static com.creatorhub.shared.profile.PlainText.stripWhitespace;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import com.creatorhub.post.PostModels.Audience;
import com.creatorhub.post.PostModels.Edit;
import com.creatorhub.post.PostModels.Status;
import tools.jackson.databind.JsonNode;

final class PostInputs {
    static final long MAX_VERSION = 9_007_199_254_740_991L;
    private static final Pattern SLUG = Pattern.compile("[a-z0-9]+(?:-[a-z0-9]+)*");
    private static final Pattern TAG = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N} _-]*");
    private static final Set<String> CREATE = Set.of("title", "slug", "teaser", "audience", "content", "tierIds", "tags");

    private PostInputs() {}

    static Edit create(JsonNode node) {
        fields(node, CREATE, "post");
        if (!node.has("title")) {
            throw invalid("A post title is required.");
        }
        return extract(node, null);
    }

    static Edit patch(JsonNode node) {
        var supported = new HashSet<>(CREATE);
        supported.add("version");
        fields(node, supported, "post");
        JsonNode version = node.path("version");
        if (!version.isIntegralNumber() || !version.canConvertToLong()) {
            throw invalid("Provide the last observed post version.");
        }
        return extract(node, version(version.longValue()));
    }

    private static Edit extract(JsonNode node, Long version) {
        return new Edit(
                node.has("title") ? plain(node.get("title"), "Title", 150, false, false) : null,
                node.has("slug") ? slug(plain(node.get("slug"), "Slug", 80, false, false)) : null,
                node.has("teaser") ? plain(node.get("teaser"), "Teaser", 500, true, true) : null,
                node.has("audience") ? choice(Audience.class, plain(node.get("audience"), "Audience", 20, false, false)) : null,
                node.has("content") ? RichText.validate(node.get("content")) : null,
                node.has("tierIds") ? tiers(node.get("tierIds")) : null,
                node.has("tags") ? tags(node.get("tags")) : null,
                version);
    }

    static long version(long version) {
        if (version < 0 || version > MAX_VERSION) {
            throw invalid("Provide a valid post version.");
        }
        return version;
    }

    static Status status(String status) {
        return status == null ? null : choice(Status.class, status);
    }

    static String publicSlug(String value) {
        String normalized = value.toLowerCase(Locale.ROOT);
        if (!legalSlug(normalized)) {
            throw PostModels.missing();
        }
        return normalized;
    }

    static String initialSlug(String title) {
        String normalized = Normalizer.normalize(title, Normalizer.Form.NFKD).toLowerCase(Locale.ROOT)
                .replaceAll("\\p{M}+", "").replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        if (normalized.length() > 80) {
            normalized = normalized.substring(0, 80).replaceAll("-$", "");
        }
        return normalized.length() < 3 ? "post" : normalized;
    }

    private static String slug(String value) {
        String normalized = value.toLowerCase(Locale.ROOT);
        if (!legalSlug(normalized)) {
            throw invalid("Use a post slug of 3 to 80 letters, digits or single hyphens.");
        }
        return normalized;
    }

    private static boolean legalSlug(String value) {
        return value.length() >= 3 && value.length() <= 80 && SLUG.matcher(value).matches();
    }

    static String tag(String value) {
        String normalized = Normalizer.normalize(stripWhitespace(value), Normalizer.Form.NFC)
                .toLowerCase(Locale.ROOT).replaceAll(" +", " ");
        if (normalized.codePointCount(0, normalized.length()) > 40 || !TAG.matcher(normalized).matches()) {
            throw invalid("Use tags of 1 to 40 letters, digits, spaces, underscores or hyphens.");
        }
        return normalized;
    }

    private static List<String> tags(JsonNode node) {
        if (!node.isArray() || node.size() > 10) {
            throw invalid("Provide at most ten post tags.");
        }
        var tags = new ArrayList<String>(node.size());
        var unique = new HashSet<String>();
        for (JsonNode value : node) {
            String tag = tag(plain(value, "Tag", 40, false, false));
            if (!unique.add(tag)) {
                throw invalid("Provide each post tag only once.");
            }
            tags.add(tag);
        }
        return List.copyOf(tags);
    }

    private static List<UUID> tiers(JsonNode node) {
        if (!node.isArray() || node.size() > 10) {
            throw invalid("Provide at most ten membership tier IDs.");
        }
        var tiers = new ArrayList<UUID>(node.size());
        var unique = new HashSet<UUID>();
        for (JsonNode value : node) {
            String raw = plain(value, "Tier ID", 36, false, false);
            UUID uuid;
            try {
                uuid = UUID.fromString(raw);
            } catch (IllegalArgumentException exception) {
                throw invalid("Provide valid membership tier IDs.");
            }
            if (!raw.equalsIgnoreCase(uuid.toString()) || !unique.add(uuid)) {
                throw invalid("Provide unique membership tier IDs.");
            }
            tiers.add(uuid);
        }
        return List.copyOf(tiers);
    }

    static String plain(JsonNode node, String label, int limit, boolean allowBlank, boolean multiline) {
        String value = stripWhitespace(text(node, label, multiline));
        if ((!allowBlank && value.isEmpty()) || value.codePointCount(0, value.length()) > limit) {
            throw invalid(label + " must contain " + (allowBlank ? "at most " : "between 1 and ") + limit + " valid characters.");
        }
        return value;
    }

    static String text(JsonNode node, String label, boolean multiline) {
        if (!node.isString()) {
            throw invalid(label + " must be text.");
        }
        String value = node.stringValue();
        if (value.codePoints().anyMatch(code -> code >= Character.MIN_SURROGATE && code <= Character.MAX_SURROGATE
                || Character.isISOControl(code) && !(multiline && (code == '\n' || code == '\r' || code == '\t')))) {
            throw invalid(label + " contains unsupported characters.");
        }
        return value;
    }

    static void fields(JsonNode node, Set<String> allowed, String label) {
        if (node == null || !node.isObject() || !allowed.containsAll(node.propertyNames())) {
            throw invalid("Use only supported " + label + " fields.");
        }
    }

    private static <T extends Enum<T>> T choice(Class<T> type, String value) {
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException exception) {
            throw invalid("Choose a supported post " + type.getSimpleName().toLowerCase(Locale.ROOT) + ".");
        }
    }
}
