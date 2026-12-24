package com.documind.common.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.documind.common.web.TraceIdFilter;
import com.documind.document.DocumentBusyException;
import com.documind.document.DuplicateDocumentException;
import com.documind.document.UploadOutcomeUnknownException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link GlobalExceptionHandler} with a small test controller and no application context (standalone MockMvc),
 * so every MVC error path can be triggered on purpose.
 */
class GlobalExceptionHandlerTest {

    private static final String SECRET_VALUE = "s3cr3t-value";

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new TestController())
            .setControllerAdvice(new GlobalExceptionHandler(new ProblemDetailFactory()))
            .addFilters(new TraceIdFilter())
            .build();

    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    @Test
    void malformedJsonIsMalformedRequestWithoutParserDetails() throws Exception {
        MvcResult result = mvc.perform(post("/test/body").contentType(MediaType.APPLICATION_JSON).content("{\"name\":"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("MALFORMED_REQUEST"))
                .andExpect(jsonPath("$.detail").value(ErrorCode.MALFORMED_REQUEST.defaultDetail()))
                .andReturn();

        assertThat(result.getResponse().getContentAsString()).doesNotContain("JSON", "jackson", "Unexpected");
    }

    @Test
    void beanValidationFailureListsFieldErrorsWithoutEchoingValues() throws Exception {
        MvcResult result = mvc.perform(post("/test/body").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\" \",\"secret\":\"" + "s3cr3t" + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.detail").value("Request validation failed"))
                .andExpect(jsonPath("$.fieldErrors.length()").value(2))
                .andReturn();

        JsonNode fieldErrors = jsonMapper.readTree(result.getResponse().getContentAsString()).get("fieldErrors");
        assertThat(fieldErrors.valueStream().map(node -> node.get("field").asString()))
                .containsExactlyInAnyOrder("name", "secret");
        assertThat(result.getResponse().getContentAsString()).doesNotContain("s3cr3t", "rejectedValue");
    }

    @Test
    void apiExceptionUsesItsCodeAndStatus() throws Exception {
        mvc.perform(get("/test/api-exception"))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("about:blank"))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.title").value("Conflict"))
                .andExpect(jsonPath("$.errorCode").value("EMAIL_ALREADY_EXISTS"))
                .andExpect(jsonPath("$.instance").value("/test/api-exception"));
    }

    @Test
    void serviceLevelValidationFailureHasTheSameShapeAsBeanValidation() throws Exception {
        mvc.perform(get("/test/validation-failed"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("newPassword"))
                .andExpect(jsonPath("$.fieldErrors[0].message").value("New password must be different"));
    }

    @Test
    void unexpectedExceptionIsAGeneric500WithoutInternalDetails() throws Exception {
        MvcResult result = mvc.perform(get("/test/boom"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.errorCode").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.detail").value(ErrorCode.INTERNAL_ERROR.defaultDetail()))
                .andReturn();

        assertThat(result.getResponse().getContentAsString())
                .doesNotContain("SELECT", "jdbc", "password_hash", "IllegalStateException", SECRET_VALUE, "\tat ");
    }

    @Test
    void wrongMethodIs405WithAllowHeader() throws Exception {
        mvc.perform(post("/test/boom"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", org.hamcrest.Matchers.containsString("GET")))
                .andExpect(jsonPath("$.errorCode").value("METHOD_NOT_ALLOWED"));
    }

    @Test
    void unsupportedContentTypeIs415() throws Exception {
        mvc.perform(post("/test/body").contentType(MediaType.TEXT_PLAIN).content("hello"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.errorCode").value("UNSUPPORTED_MEDIA_TYPE"));
    }

    @Test
    void unknownRouteIs404() throws Exception {
        mvc.perform(get("/test/does-not-exist"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));
    }

    @Test
    void traceIdInTheBodyMatchesTheResponseHeader() throws Exception {
        MvcResult result = mvc.perform(get("/test/api-exception")).andReturn();

        String header = result.getResponse().getHeader(TraceIdFilter.TRACE_ID_HEADER);
        JsonNode body = jsonMapper.readTree(result.getResponse().getContentAsString());
        assertThat(header).matches("[0-9a-f]{16}");
        assertThat(body.get("traceId").asString()).isEqualTo(header);
        assertThat(body.get("timestamp").asString()).isNotBlank();
    }

    @Test
    void springSecurityExceptionsAreNotTurnedInto500() {
        assertThatThrownBy(() -> mvc.perform(get("/test/denied")))
                .rootCause()
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void duplicateDocumentIncludesExistingDocumentIdAtTopLevel() throws Exception {
        mvc.perform(get("/test/duplicate-document"))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("DUPLICATE_DOCUMENT"))
                .andExpect(jsonPath("$.existingDocumentId").value(TestController.EXISTING_DOC_ID.toString()));
    }

    @Test
    void maxUploadSizeExceededReturns413FileTooLargeWithoutFrameworkDetail() throws Exception {
        MvcResult result = mvc.perform(get("/test/too-large"))
                .andExpect(status().isContentTooLarge())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errorCode").value("FILE_TOO_LARGE"))
                .andExpect(jsonPath("$.detail").value(ErrorCode.FILE_TOO_LARGE.defaultDetail()))
                .andReturn();

        assertThat(result.getResponse().getContentAsString())
                .doesNotContain("MaxUploadSizeExceededException", "20971520");
    }

    @Test
    void documentBusyAndUploadOutcomeUnknownUseAgreedStatuses() throws Exception {
        mvc.perform(get("/test/document-busy"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("DOCUMENT_BUSY"));
        mvc.perform(get("/test/upload-unknown"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.errorCode").value("UPLOAD_OUTCOME_UNKNOWN"));
    }

    @RestController
    @RequestMapping("/test")
    static class TestController {

        static final UUID EXISTING_DOC_ID = UUID.fromString("c4d2e8a1-0000-0000-0000-000000000001");

        record Body(@NotBlank String name, @Size(min = 8) String secret) {
        }

        @PostMapping("/body")
        String body(@Valid @RequestBody Body body) {
            return "ok";
        }

        @GetMapping("/api-exception")
        void apiException() {
            throw new ApiException(ErrorCode.EMAIL_ALREADY_EXISTS);
        }

        @GetMapping("/validation-failed")
        void validationFailed() {
            throw new ValidationFailedException("newPassword", "New password must be different");
        }

        @GetMapping("/boom")
        void boom() {
            throw new IllegalStateException(
                    "SELECT * FROM users WHERE password_hash = '" + SECRET_VALUE + "'; jdbc:postgresql://db-internal");
        }

        @GetMapping("/denied")
        void denied() {
            throw new AccessDeniedException("denied");
        }

        @GetMapping("/duplicate-document")
        void duplicateDocument() {
            throw new DuplicateDocumentException(EXISTING_DOC_ID);
        }

        @GetMapping("/too-large")
        void tooLarge() {
            throw new MaxUploadSizeExceededException(20971520L);
        }

        @GetMapping("/document-busy")
        void documentBusy() {
            throw new DocumentBusyException();
        }

        @GetMapping("/upload-unknown")
        void uploadUnknown() {
            throw new UploadOutcomeUnknownException();
        }
    }
}
