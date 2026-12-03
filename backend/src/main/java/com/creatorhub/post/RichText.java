package com.creatorhub.post;

import static com.creatorhub.post.PostModels.invalid;
import static com.creatorhub.shared.profile.PlainText.stripWhitespace;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Set;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

final class RichText {
    private static final int MAX_BLOCKS = 100;
    private static final int MAX_BODY_CHARACTERS = 40_000;
    private static final int MAX_INLINE_SPANS = 100;
    private static final int MAX_LIST_ITEMS = 100;
    private static final Set<String> TEXT_BLOCK = Set.of("type", "spans");
    private static final Set<String> HEADING = Set.of("type", "level", "spans");
    private static final Set<String> LIST = Set.of("type", "items");
    private static final Set<String> CODE = Set.of("type", "text");
    private static final Set<String> INLINE = Set.of("text", "bold", "italic", "code", "href");

    private RichText() {}

    static JsonNode empty() {
        return JsonNodeFactory.instance.arrayNode();
    }

    static JsonNode validate(JsonNode content) {
        if (!content.isArray() || content.size() > MAX_BLOCKS) {
            throw invalid("The post document must contain at most 100 blocks.");
        }
        long length = 0;
        for (JsonNode block : content) {
            length += blockLength(block);
            if (length > MAX_BODY_CHARACTERS) {
                throw invalid("The post body must contain at most 40,000 characters.");
            }
        }
        return content;
    }

    static boolean hasText(JsonNode content) {
        for (JsonNode block : content) {
            if (nonblank(block.path("text"))) {
                return true;
            }
            for (JsonNode span : block.path("spans")) {
                if (nonblank(span.path("text"))) {
                    return true;
                }
            }
            for (JsonNode item : block.path("items")) {
                for (JsonNode span : item) {
                    if (nonblank(span.path("text"))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean nonblank(JsonNode value) {
        return value.isString() && !stripWhitespace(value.stringValue()).isEmpty();
    }

    private static long blockLength(JsonNode block) {
        return switch (PostInputs.text(block.path("type"), "Block type", false)) {
            case "paragraph", "quote" -> {
                PostInputs.fields(block, TEXT_BLOCK, "rich text");
                yield spans(block.path("spans"));
            }
            case "heading" -> {
                PostInputs.fields(block, HEADING, "rich text");
                JsonNode level = block.path("level");
                if (!level.isIntegralNumber() || !level.canConvertToInt()
                        || (level.intValue() != 2 && level.intValue() != 3)) {
                    throw invalid("Headings must use level 2 or 3.");
                }
                yield spans(block.path("spans"));
            }
            case "orderedList", "unorderedList" -> {
                PostInputs.fields(block, LIST, "rich text");
                JsonNode items = block.path("items");
                if (!items.isArray() || items.isEmpty() || items.size() > MAX_LIST_ITEMS) {
                    throw invalid("Provide between 1 and 100 list items.");
                }
                long length = 0;
                for (JsonNode item : items) {
                    length += spans(item);
                }
                yield length;
            }
            case "codeBlock" -> {
                PostInputs.fields(block, CODE, "rich text");
                yield length(PostInputs.text(block.path("text"), "Code block", true));
            }
            default -> throw invalid("The post contains an unsupported rich text block.");
        };
    }

    private static long spans(JsonNode spans) {
        if (!spans.isArray() || spans.size() > MAX_INLINE_SPANS) {
            throw invalid("A rich text block or list item may have at most 100 spans.");
        }
        long length = 0;
        for (JsonNode span : spans) {
            PostInputs.fields(span, INLINE, "rich text");
            length += length(PostInputs.text(span.path("text"), "Rich text span", true));
            for (String flag : Set.of("bold", "italic", "code")) {
                if (span.has(flag) && !span.get(flag).isBoolean()) {
                    throw invalid("Rich text formatting flags must be true or false.");
                }
            }
            if (span.has("href")) {
                link(PostInputs.text(span.get("href"), "Link", false));
            }
        }
        return length;
    }

    private static int length(String value) {
        return value.codePointCount(0, value.length());
    }

    private static void link(String value) {
        if (value.length() <= 2048) {
            try {
                URI url = new URI(value);
                if ("https".equalsIgnoreCase(url.getScheme()) && url.getHost() != null
                        && url.getRawUserInfo() == null && url.getPort() <= 65_535) {
                    return;
                }
            } catch (URISyntaxException ignored) {
                // Return the same validation message for unsupported or malformed URLs.
            }
        }
        throw invalid("Use an absolute HTTPS link without credentials.");
    }
}
