package com.creatorhub.engagement;

import com.creatorhub.shared.exception.ApiProblem;
import org.springframework.http.HttpStatus;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.Set;
import java.util.UUID;

import static com.creatorhub.engagement.EngagementModels.invalid;

final class EngagementInput {
    private static final int REQUEST_LIMIT = 32 * 1024;
    private static final int BODY_LIMIT = 2_000;
    private static final ObjectReader READER = JsonMapper.builder(JsonFactory.builder()
                    .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(3).build()).build())
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build().reader();

    private EngagementInput() {}

    record Create(UUID id, String body, UUID parentId) {}
    record Edit(String body, long version) {}

    static Create create(InputStream input) {
        JsonNode node = object(input, Set.of("id", "body", "parentId"));
        JsonNode parent = node.path("parentId");
        return new Create(id(node.path("id")), commentBody(node.path("body")), parent.isMissingNode() || parent.isNull() ? null : id(parent));
    }

    static Edit edit(InputStream input) {
        JsonNode node = object(input, Set.of("body", "version"));
        JsonNode version = node.path("version");
        if (!version.isIntegralNumber() || !version.canConvertToLong() || version.longValue() < 0
                || version.longValue() > 9007199254740991L) throw invalid("Provide the current comment version.");
        return new Edit(commentBody(node.path("body")), version.longValue());
    }

    static UUID pin(InputStream input) {
        return id(object(input, Set.of("commentId")).path("commentId"));
    }

    private static JsonNode object(InputStream input, Set<String> fields) {
        try {
            byte[] bytes = input.readNBytes(REQUEST_LIMIT + 1);
            if (bytes.length > REQUEST_LIMIT) {
                throw new ApiProblem(HttpStatus.CONTENT_TOO_LARGE, "engagement_input_too_large", "The engagement request is too large.");
            }
            JsonNode object = READER.readTree(bytes);
            if (object == null || !object.isObject() || !fields.containsAll(object.propertyNames())) {
                throw invalid("Provide an object with the supported request fields.");
            }
            return object;
        } catch (IOException | JacksonException exception) {
            throw invalid("Provide valid JSON with unique fields.");
        }
    }

    private static UUID id(JsonNode field) {
        if (field.isString()) {
            String value = field.stringValue();
            if (value.matches("(?i)[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")) return UUID.fromString(value);
        }
        throw invalid("Provide a valid comment identifier.");
    }

    private static String commentBody(JsonNode field) {
        if (!field.isString()) throw invalid("Provide comment text.");
        String text = field.stringValue().replace("\r\n", "\n").replace('\r', '\n').strip();
        if (text.codePointCount(0, text.length()) > BODY_LIMIT || text.codePoints().noneMatch(EngagementInput::visible)
                || text.codePoints().anyMatch(EngagementInput::unsupported)) {
            throw invalid("Use 1 to 2000 characters of plain text without unsupported control characters.");
        }
        return text;
    }

    private static boolean unsupported(int point) {
        return Character.isISOControl(point) && point != '\n' && point != '\t'
                || point >= Character.MIN_SURROGATE && point <= Character.MAX_SURROGATE;
    }

    private static boolean visible(int point) {
        return !Character.isWhitespace(point) && !Character.isSpaceChar(point) && Character.getType(point) != Character.FORMAT;
    }
}
