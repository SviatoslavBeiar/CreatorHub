package com.creatorhub.engagement;

import com.creatorhub.shared.exception.ApiProblem;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EngagementInputTest {
    @Test
    void normalizesLineEndingsAndKeepsMarkupAsLiteralPlainText() {
        UUID id = UUID.randomUUID();
        var parsed = EngagementInput.create(input("""
                {"id":"%s","body":"  <script>sample</script>\\r\\n🎨  ","parentId":null}
                """.formatted(id)));
        assertThat(parsed.id()).isEqualTo(id);
        assertThat(parsed.parentId()).isNull();
        assertThat(parsed.body()).isEqualTo("<script>sample</script>\n🎨");
    }

    @Test
    void countsCodePointsAndRejectsWhitespaceControlsAndSurrogates() {
        assertThat(EngagementInput.edit(edit("🎨".repeat(2_000))).body()).hasSize(4_000);
        for (String invalid : new String[]{"🎨".repeat(2_001), " \\t\\n", "\\u00a0\\u200d", "text\\u0000", "text\\ud800"}) {
            assertThatThrownBy(() -> EngagementInput.edit(edit(invalid))).isInstanceOfSatisfying(ApiProblem.class,
                    problem -> assertThat(problem.code()).isEqualTo("validation_failed"));
        }
    }

    @Test
    void rejectsUnknownOrRepeatedFieldsAndOversizedJson() {
        for (String invalid : new String[]{"""
                {"version":0,"body":"first","body":"second"}
                """, """
                {"version":0,"body":"hello","authorId":"another"}
                """, """
                {"version":-1,"body":"hello"}
                """, """
                {"version":0,"body":"hello"} []
                """}) {
            assertThatThrownBy(() -> EngagementInput.edit(input(invalid))).isInstanceOfSatisfying(ApiProblem.class,
                    problem -> assertThat(problem.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        assertThatThrownBy(() -> EngagementInput.edit(edit("x".repeat(33_000)))).isInstanceOfSatisfying(ApiProblem.class,
                problem -> assertThat(problem.status()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE));
    }

    private static ByteArrayInputStream edit(String text) {
        return input("{\"version\":0,\"body\":\"" + text + "\"}");
    }

    private static ByteArrayInputStream input(String value) {
        return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
    }
}
