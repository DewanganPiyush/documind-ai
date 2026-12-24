package com.documind.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.documind.common.exception.ErrorCode;
import com.documind.common.exception.ProblemDetailFactory;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.json.JsonMapper;

class ProblemDetailErrorControllerTest {

    private static final String SENSITIVE_MESSAGE =
            "Connection refused: jdbc:postgresql://db-internal:5432/documind; SELECT id, email, role FROM users";

    private final ProblemDetailFactory factory = new ProblemDetailFactory();
    private final ProblemDetailErrorController controller = new ProblemDetailErrorController(factory);
    private final JsonMapper jsonMapper = JsonMapper.builder().build();

    @Test
    void anUnexpectedExceptionBecomesAGeneric500WithoutAnyInternalDetails() {
        MockHttpServletRequest request = errorDispatch(500, "/api/v1/users/me");
        request.setAttribute(RequestDispatcher.ERROR_EXCEPTION, new DataAccessResourceFailureException(SENSITIVE_MESSAGE));
        request.setAttribute(RequestDispatcher.ERROR_MESSAGE, SENSITIVE_MESSAGE);
        request.setAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE, "trace-500");

        ResponseEntity<ProblemDetail> response = controller.handleError(request);

        assertThat(response.getStatusCode().value()).isEqualTo(500);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(response.getHeaders().getFirst(TraceIdFilter.TRACE_ID_HEADER)).isEqualTo("trace-500");
        ProblemDetail body = response.getBody();
        assertThat(body.getDetail()).isEqualTo(ErrorCode.INTERNAL_ERROR.defaultDetail());
        assertThat(body.getInstance()).isEqualTo(URI.create("/api/v1/users/me"));
        assertThat(body.getProperties())
                .containsEntry("errorCode", "INTERNAL_ERROR")
                .containsEntry("traceId", "trace-500");

        String json = jsonMapper.writeValueAsString(factory.toJsonMap(body));
        assertThat(json).doesNotContain("jdbc:", "SELECT", "db-internal", "DataAccessResourceFailureException",
                "org.springframework", "Exception", "\tat ");
    }

    @Test
    void aServerErrorStatusWithoutExceptionIsAlso500() {
        ResponseEntity<ProblemDetail> response = controller.handleError(errorDispatch(503, "/api/v1/documents"));

        assertThat(response.getStatusCode().value()).isEqualTo(500);
        assertThat(response.getBody().getProperties()).containsEntry("errorCode", "INTERNAL_ERROR");
    }

    @Test
    void aStatusWithoutAGenericCodeIsTreatedAsUnexpected() {
        ResponseEntity<ProblemDetail> response = controller.handleError(errorDispatch(418, "/x"));

        assertThat(response.getStatusCode().value()).isEqualTo(500);
        assertThat(response.getBody().getProperties()).containsEntry("errorCode", "INTERNAL_ERROR");
    }

    @Test
    void knownContainerStatusesKeepTheirStatusAndGenericCode() {
        ResponseEntity<ProblemDetail> notFound = controller.handleError(errorDispatch(404, "/missing"));
        ResponseEntity<ProblemDetail> forbidden = controller.handleError(errorDispatch(403, "/swagger-ui.html"));

        assertThat(notFound.getStatusCode().value()).isEqualTo(404);
        assertThat(notFound.getBody().getProperties()).containsEntry("errorCode", "NOT_FOUND");
        assertThat(forbidden.getStatusCode().value()).isEqualTo(403);
        assertThat(forbidden.getBody().getProperties()).containsEntry("errorCode", "ACCESS_DENIED");
    }

    @Test
    void aDirectCallWithoutErrorAttributesIsNotFound() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/error");
        request.setAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE, "trace-direct");

        ResponseEntity<ProblemDetail> response = controller.handleError(request);

        assertThat(response.getStatusCode().value()).isEqualTo(404);
        assertThat(response.getBody().getProperties()).containsEntry("errorCode", "NOT_FOUND");
    }

    @Test
    void withoutATraceIdAttributeOneNewIdIsUsedForHeaderAndBody() {
        MockHttpServletRequest request = errorDispatch(500, "/x");
        request.setAttribute(RequestDispatcher.ERROR_EXCEPTION, new IllegalStateException("boom"));

        ResponseEntity<ProblemDetail> response = controller.handleError(request);

        String header = response.getHeaders().getFirst(TraceIdFilter.TRACE_ID_HEADER);
        assertThat(header).matches("[0-9a-f]{16}");
        assertThat(response.getBody().getProperties()).containsEntry("traceId", header);
    }

    private static MockHttpServletRequest errorDispatch(int status, String originalUri) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/error");
        request.setDispatcherType(DispatcherType.ERROR);
        request.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, status);
        request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, originalUri);
        return request;
    }
}
