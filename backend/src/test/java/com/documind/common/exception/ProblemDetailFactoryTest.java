package com.documind.common.exception;

import static org.assertj.core.api.Assertions.assertThat;

import com.documind.common.web.TraceIdFilter;
import jakarta.servlet.RequestDispatcher;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.mock.web.MockHttpServletRequest;

class ProblemDetailFactoryTest {

    private static final Instant NOW = Instant.parse("2026-12-24T01:00:00Z");

    private final ProblemDetailFactory factory = new ProblemDetailFactory(Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void buildsTheAgreedErrorShape() {
        MockHttpServletRequest request = request("POST", "/api/v1/auth/register");
        request.setQueryString("token=secret");

        ProblemDetail problem = factory.create(request, ErrorCode.EMAIL_ALREADY_EXISTS);

        assertThat(problem.getType()).isEqualTo(URI.create("about:blank"));
        assertThat(problem.getStatus()).isEqualTo(409);
        assertThat(problem.getTitle()).isEqualTo("Conflict");
        assertThat(problem.getDetail()).isEqualTo(ErrorCode.EMAIL_ALREADY_EXISTS.defaultDetail());
        assertThat(problem.getInstance()).isEqualTo(URI.create("/api/v1/auth/register"));   // no query string
        assertThat(problem.getProperties())
                .containsEntry("errorCode", "EMAIL_ALREADY_EXISTS")
                .containsEntry("timestamp", "2026-12-24T01:00:00Z")
                .containsEntry("traceId", "trace-1")
                .doesNotContainKey("fieldErrors");
    }

    @Test
    void fieldErrorsAreIncludedWhenPresent() {
        List<InvalidField> errors = List.of(new InvalidField("email", "must be a well-formed email address"));

        ProblemDetail problem = factory.create(request("POST", "/x"), ErrorCode.VALIDATION_FAILED,
                HttpStatus.BAD_REQUEST, "Request validation failed", errors);

        assertThat(problem.getProperties()).containsEntry("fieldErrors", errors);
    }

    @Test
    void aGenericCodeCanCarryADifferentFrameworkStatus() {
        HttpStatusCode contentTooLarge = HttpStatusCode.valueOf(413);

        ProblemDetail problem = factory.create(request("POST", "/x"), ErrorCode.MALFORMED_REQUEST, contentTooLarge,
                ErrorCode.MALFORMED_REQUEST.defaultDetail(), List.of());

        assertThat(problem.getStatus()).isEqualTo(413);
        assertThat(problem.getTitle()).isEqualTo(HttpStatus.resolve(413).getReasonPhrase());
        assertThat(problem.getProperties()).containsEntry("errorCode", "MALFORMED_REQUEST");
    }

    @Test
    void duringAnErrorDispatchTheInstanceIsTheOriginalPath() {
        MockHttpServletRequest request = request("GET", "/error");
        request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/api/v1/users/me");

        ProblemDetail problem = factory.create(request, ErrorCode.INTERNAL_ERROR);

        assertThat(problem.getInstance()).isEqualTo(URI.create("/api/v1/users/me"));
    }

    @Test
    void aMissingTraceIdIsGeneratedOnceAndReused() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/x");

        Object first = factory.create(request, ErrorCode.NOT_FOUND).getProperties().get("traceId");
        Object second = factory.create(request, ErrorCode.NOT_FOUND).getProperties().get("traceId");

        assertThat(first).isInstanceOf(String.class).isEqualTo(second);
        assertThat(request.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE)).isEqualTo(first);
    }

    @Test
    void jsonMapIsFlatWithTheExtraFieldsAtTopLevel() {
        ProblemDetail problem = factory.create(request("GET", "/api/v1/documents"),
                ErrorCode.AUTHENTICATION_REQUIRED);

        Map<String, Object> json = factory.toJsonMap(problem);

        assertThat(json.keySet()).containsExactly(
                "type", "title", "status", "detail", "instance", "errorCode", "timestamp", "traceId");
        assertThat(json).containsEntry("type", "about:blank")
                .containsEntry("status", 401)
                .containsEntry("instance", "/api/v1/documents")
                .containsEntry("errorCode", "AUTHENTICATION_REQUIRED")
                .doesNotContainKey("properties");
    }

    @Test
    void extraPropertiesAreIncludedAtTopLevelWithoutOverwritingReservedFields() {
        Map<String, Object> extra = Map.of(
                "existingDocumentId", "c4d2e8a1-0000-0000-0000-000000000001",
                "errorCode", "HIJACKED",
                "traceId", "hijacked-trace",
                "timestamp", "1999-01-01T00:00:00Z");

        ProblemDetail problem = factory.create(request("POST", "/api/v1/documents/upload"),
                ErrorCode.DUPLICATE_DOCUMENT, HttpStatus.CONFLICT, ErrorCode.DUPLICATE_DOCUMENT.defaultDetail(),
                List.of(), extra);

        Map<String, Object> json = factory.toJsonMap(problem);
        assertThat(json)
                .containsEntry("existingDocumentId", "c4d2e8a1-0000-0000-0000-000000000001")
                .containsEntry("errorCode", "DUPLICATE_DOCUMENT")
                .containsEntry("traceId", "trace-1")
                .containsEntry("timestamp", "2026-12-24T01:00:00Z");
    }

    private static MockHttpServletRequest request(String method, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE, "trace-1");
        return request;
    }
}
