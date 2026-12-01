package com.creatorhub.shared.exception;

import com.creatorhub.auth.security.AccessIdentity;
import com.jayway.jsonpath.JsonPath;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = RestExceptionHandlerTest.FailingController.class,
        excludeAutoConfiguration = UserDetailsServiceAutoConfiguration.class,
        excludeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = AccessIdentity.class))
@AutoConfigureMockMvc(addFilters = false)
@ExtendWith(OutputCaptureExtension.class)
@Import(RestExceptionHandlerTest.FailingController.class)
@ActiveProfiles("test")
class RestExceptionHandlerTest {

    private final MockMvc mvc;

    @Autowired
    RestExceptionHandlerTest(MockMvc mvc) {
        this.mvc = mvc;
    }

    @ParameterizedTest
    @ValueSource(ints = {404, 409, 422})
    void mapsDomainFailuresToProblemDetails(int code) throws Exception {
        mvc.perform(get("/test/failure/{code}", code))
                .andExpect(status().is(code))
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("about:blank"))
                .andExpect(jsonPath("$.status").value(code))
                .andExpect(jsonPath("$.detail").value("Client-safe explanation."));
    }

    @Test
    void describesBodyValidationWithoutEchoingTheRejectedValue() throws Exception {
        mvc.perform(post("/test/body")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"label":"private-input-value"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("Request validation failed."))
                .andExpect(jsonPath("$.errors[0].field").value("label"))
                .andExpect(jsonPath("$.errors[0].message").value("The value has an invalid length or size."))
                .andExpect(content().string(not(containsString("private-input-value"))));
    }

    @Test
    void describesQueryParameterValidationWithTheSameErrorShape() throws Exception {
        mvc.perform(get("/test/query").param("page", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.errors[0].field").value("page"))
                .andExpect(jsonPath("$.errors[0].message").value("The value is invalid."));
    }

    @Test
    void returnsSanitizedProblemDetailsForMalformedRequests() throws Exception {
        mvc.perform(post("/test/body").contentType(MediaType.APPLICATION_JSON).content("private-malformed-body"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("about:blank"))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(content().string(not(containsString("private-malformed-body"))));
    }

    @Test
    void correlatesAnUnexpectedFailureWithoutExposingItsMessage(CapturedOutput output) throws Exception {
        String response = mvc.perform(get("/test/unexpected").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("The server could not complete the request."))
                .andExpect(jsonPath("$.instance").value(startsWith("urn:uuid:")))
                .andExpect(content().string(not(containsString("private-server-value"))))
                .andReturn().getResponse().getContentAsString();
        String instance = JsonPath.read(response, "$.instance");
        assertThat(output.getAll())
                .contains("Request handling failed", instance.substring("urn:uuid:".length()))
                .doesNotContain("private-server-value");
    }

    @RestController
    static class FailingController {

        @GetMapping("/test/failure/{code}")
        void fail(@PathVariable int code) {
            String detail = "Client-safe explanation.";
            throw switch (code) {
                case 404 -> new ResourceNotFoundException(detail);
                case 409 -> new ConflictException(detail);
                case 422 -> new BusinessRuleViolationException(detail);
                default -> new IllegalArgumentException("Invalid fixture status");
            };
        }

        @PostMapping("/test/body")
        void validateBody(@Valid @RequestBody SampleRequest request) {}

        @GetMapping("/test/query")
        void validateQuery(@RequestParam @Min(1) int page) {}

        @GetMapping("/test/unexpected")
        void failUnexpectedly() {
            throw new IllegalStateException("private-server-value");
        }
    }

    record SampleRequest(@Size(max = 3) String label) {}
}
