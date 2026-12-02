package com.creatorhub.user;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.creatorhub.shared.exception.ApiProblem;
import com.creatorhub.user.ProfileResponses.Platform;
import com.creatorhub.user.ProfileResponses.SocialLink;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;

record ProfilePatch(String username, String displayName, Edit<String> bio, Edit<String> location,
                    ProfileVisibility visibility, List<SocialLink> socialLinks) {
    private static final Set<String> FIELDS =
            Set.of("username", "displayName", "bio", "location", "visibility", "socialLinks");

    static ProfilePatch from(JsonNode node) {
        if (node == null || !node.isObject() || !FIELDS.containsAll(node.propertyNames())) {
            throw invalid("Use only supported profile fields.");
        }
        String username = node.has("username") ? requiredText(node.get("username"), "username", 32) : null;
        String name = node.has("displayName") ? requiredText(node.get("displayName"), "displayName", 100) : null;
        ProfileVisibility visibility = node.has("visibility")
                ? value(ProfileVisibility.class, node.get("visibility"), "visibility") : null;
        return new ProfilePatch(username, name, optionalText(node, "bio", 1_000), optionalText(node, "location", 100),
                visibility, node.has("socialLinks") ? links(node.get("socialLinks")) : null);
    }

    private static String requiredText(JsonNode node, String name, int maximum) {
        String value = text(node, name, maximum);
        if (value.isEmpty()) {
            throw invalid(name + " is required.");
        }
        return value;
    }

    private static Edit<String> optionalText(JsonNode node, String name, int maximum) {
        if (!node.has(name)) {
            return new Edit<>(false, null);
        }
        JsonNode field = node.get(name);
        String value = field.isNull() ? "" : text(field, name, maximum);
        return new Edit<>(true, value.isEmpty() ? null : value);
    }

    private static String text(JsonNode node, String name, int maximum) {
        if (!node.isString()) {
            throw invalid(name + " must be text.");
        }
        String value = node.stringValue();
        boolean multiline = name.equals("bio");
        if (multiline) {
            value = value.replace("\r\n", "\n").replace('\r', '\n');
        }
        value = stripUnicodeWhitespace(value);
        if (value.codePointCount(0, value.length()) > maximum || value.codePoints().anyMatch(code ->
                code >= Character.MIN_SURROGATE && code <= Character.MAX_SURROGATE
                        || Character.isISOControl(code) && !(multiline && (code == '\n' || code == '\t')))) {
            throw invalid(name + " is too long or contains unsupported characters.");
        }
        return value;
    }

    private static String stripUnicodeWhitespace(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && whitespace(value.charAt(start))) {
            start++;
        }
        while (end > start && whitespace(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end);
    }

    private static boolean whitespace(char value) {
        return Character.isSpaceChar(value) || value >= '\t' && value <= '\r' || value == 0x85;
    }

    private static <E extends Enum<E>> E value(Class<E> type, JsonNode node, String field) {
        String input = requiredText(node, field, 32);
        try {
            return Enum.valueOf(type, input);
        } catch (IllegalArgumentException exception) {
            throw invalid(field + " is not supported.");
        }
    }

    private static List<SocialLink> links(JsonNode node) {
        if (!node.isArray() || node.size() > 8) {
            throw invalid("Provide up to eight social links.");
        }
        Set<URI> seen = new HashSet<>();
        List<SocialLink> links = new ArrayList<>();
        for (JsonNode link : node) {
            if (!link.isObject() || !Set.of("platform", "url").equals(Set.copyOf(link.propertyNames()))) {
                throw invalid("Each social link must include its platform and URL.");
            }
            Platform platform = value(Platform.class, link.get("platform"), "platform");
            String url = requiredText(link.get("url"), "url", 2_048);
            URI parsed;
            try {
                parsed = URI.create(url);
            } catch (IllegalArgumentException exception) {
                throw invalid("Provide a valid HTTPS social link.");
            }
            if (!"https".equalsIgnoreCase(parsed.getScheme()) || parsed.getHost() == null
                    || parsed.getUserInfo() != null || parsed.getPort() > 65_535) {
                throw invalid("Each social link must be an HTTPS URL without embedded credentials.");
            }
            String asciiUrl = "https" + parsed.toASCIIString().substring("https".length());
            if (asciiUrl.length() > 2_048) {
                throw invalid("The encoded social link is too long.");
            }
            if (!seen.add(URI.create(asciiUrl).normalize())) {
                throw invalid("Each social link must be distinct.");
            }
            links.add(new SocialLink(platform, asciiUrl));
        }
        return List.copyOf(links);
    }

    static ApiProblem invalid(String detail) {
        return new ApiProblem(HttpStatus.BAD_REQUEST, "validation_failed", detail);
    }

    record Edit<T>(boolean present, T value) {
        T apply(T current) {
            return present ? value : current;
        }
    }
}
