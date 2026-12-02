package com.creatorhub.shared.profile;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.creatorhub.shared.exception.ApiProblem;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;

public final class SocialLinks {

    private SocialLinks() {}

    public static List<Link> parse(JsonNode node) {
        if (!node.isArray() || node.size() > 8) {
            throw invalid("Provide up to eight social links.");
        }
        Set<URI> seen = new HashSet<>();
        List<Link> links = new ArrayList<>();
        for (JsonNode link : node) {
            if (!link.isObject() || !Set.of("platform", "url").equals(Set.copyOf(link.propertyNames()))) {
                throw invalid("Each social link must include its platform and URL.");
            }
            Platform platform;
            try {
                platform = Platform.valueOf(text(link.get("platform"), 32));
            } catch (IllegalArgumentException exception) {
                throw invalid("platform is not supported.");
            }
            String url = text(link.get("url"), 2_048);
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
            links.add(new Link(platform, asciiUrl));
        }
        return List.copyOf(links);
    }

    private static String text(JsonNode node, int maximum) {
        if (!node.isString()) {
            throw invalid("Social link platform and URL must be text.");
        }
        String text = PlainText.stripWhitespace(node.stringValue());
        if (text.isEmpty() || text.codePointCount(0, text.length()) > maximum || text.codePoints().anyMatch(code ->
                Character.isISOControl(code) || code >= Character.MIN_SURROGATE && code <= Character.MAX_SURROGATE)) {
            throw invalid("The social link contains invalid text.");
        }
        return text;
    }

    private static ApiProblem invalid(String detail) {
        return new ApiProblem(HttpStatus.BAD_REQUEST, "validation_failed", detail);
    }

    public record Link(Platform platform, String url) {}

    public enum Platform {
        WEBSITE, GITHUB, INSTAGRAM, YOUTUBE, TIKTOK, TWITCH, LINKEDIN, X, OTHER
    }
}
