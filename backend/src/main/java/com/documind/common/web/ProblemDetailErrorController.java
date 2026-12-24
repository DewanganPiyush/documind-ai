package com.documind.common.web;

import com.documind.common.exception.ErrorCode;
import com.documind.common.exception.ProblemDetailFactory;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Replaces Spring Boot's default {@code /error} handler, so errors that escape the servlet filters still use the
 * agreed {@code ProblemDetail} format.
 *
 * <p><b>When does this run?</b> An exception thrown in a filter (for example a database failure inside the JWT
 * filter) never reaches Spring MVC, so {@code GlobalExceptionHandler} can't handle it. The servlet container
 * then performs an <i>ERROR dispatch</i> to the error path, which lands here. Spring Boot backs off its own
 * {@code BasicErrorController} because an {@link ErrorController} bean exists.
 *
 * <p>The path is Boot's configurable error path ({@code spring.web.error.path}, default {@code /error}), the
 * same expression {@code BasicErrorController} uses, so it always matches the error page Boot registers with
 * the container.
 *
 * <p><b>What is never exposed:</b> exception messages, the container's error message, SQL, class names and
 * stack traces. The detail text is fixed; the exception is logged on the server with the {@code traceId}.
 */
@RestController
@RequestMapping("${spring.web.error.path:${error.path:/error}}")
public class ProblemDetailErrorController implements ErrorController {

    private static final Logger log = LoggerFactory.getLogger(ProblemDetailErrorController.class);

    private final ProblemDetailFactory problems;

    public ProblemDetailErrorController(ProblemDetailFactory problems) {
        this.problems = problems;
    }

    @RequestMapping
    public ResponseEntity<ProblemDetail> handleError(HttpServletRequest request) {
        Throwable exception = request.getAttribute(RequestDispatcher.ERROR_EXCEPTION) instanceof Throwable t
                ? t : null;
        Integer status = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE) instanceof Integer s ? s : null;

        ErrorCode code;
        if (exception == null && status == null) {
            code = ErrorCode.NOT_FOUND;                      // called directly, not by the container
        } else if (exception != null) {
            code = ErrorCode.INTERNAL_ERROR;                 // anything thrown is unexpected at this point
        } else {
            code = ErrorCode.forHttpStatus(status);          // 5xx and unknown statuses -> INTERNAL_ERROR
        }

        String traceId = TraceIdFilter.traceIdOf(request);
        if (code == ErrorCode.INTERNAL_ERROR) {
            logOnce(request, status, exception, traceId);
        }

        ProblemDetail body = problems.create(request, code);
        // Re-set the header: the container may reset response headers before the ERROR dispatch.
        return ResponseEntity.status(code.status())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .header(TraceIdFilter.TRACE_ID_HEADER, traceId)
                .body(body);
    }

    /** The container's own log line has no trace ID (MDC was cleared when the filters unwound), so log it here. */
    private static void logOnce(HttpServletRequest request, Integer status, Throwable exception, String traceId) {
        boolean putTraceId = MDC.get(TraceIdFilter.MDC_KEY) == null;
        if (putTraceId) {
            MDC.put(TraceIdFilter.MDC_KEY, traceId);
        }
        try {
            log.error("Unhandled error (status {}) for {}", status,
                    request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI), exception);
        } finally {
            if (putTraceId) {
                MDC.remove(TraceIdFilter.MDC_KEY);
            }
        }
    }
}
