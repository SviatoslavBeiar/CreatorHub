package com.creatorhub.creator;

import com.creatorhub.shared.exception.ApiProblem;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CreatorInputsTest {
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void normalizesUnicodeBoundariesWithoutChangingInternalText() {
        var result = CreatorInputs.patch(json.readTree("""
                {"slug":"\u00a0Example-Creator\u00a0","displayName":"  Example Creator  "}
                """));
        assertThat(result.slug()).isEqualTo("example-creator");
        assertThat(result.displayName()).isEqualTo("Example Creator");
    }

    @Test
    void distinguishesAMissingFieldFromAnExplicitClear() {
        var result = CreatorInputs.patch(json.readTree("""
                {"about":null}
                """));
        assertThat(result.about().apply("Previous about")).isNull();
        assertThat(result.tagline().apply("Previous tagline")).isEqualTo("Previous tagline");
    }

    @Test
    void refusesToParseSystemManagedFieldsAsCreatorEdits() {
        assertThatThrownBy(() -> CreatorInputs.patch(json.readTree("""
                {"displayName":"Example Creator","publicationStatus":"PUBLISHED"}
                """))).isInstanceOf(ApiProblem.class).hasMessage("Use only supported creator fields.");
    }
}
