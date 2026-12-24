package com.documind.common.exception;

import com.documind.common.web.TraceIdFilter;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;

/**
 * The single place where every error body is built (RFC 9457 {@code ProblemDetail}, docs/api-documentation.md
 * §6.1). Used by {@link GlobalExceptionHandler} (errors inside Spring MVC), the Spring Security 401/403
 * handlers (errors in the filter chain) and the {@code /error} controller (errors that escape the filters),
 * so all three produce exactly the same JSON.
 *
 * <p>Extra fields: {@code errorCode}, {@code timestamp}, {@code traceId} and, for validation errors,
 * {@code fieldErrors}. The {@code traceId} always comes from the request attribute set by {@link TraceIdFilter},
 * never from the logging MDC, so it is still available during an ERROR dispatch.
 */
@Component
public class ProblemDetailFactory {

    /** RFC 9457 default problem type, shown explicitly as in the API contract (docs/api-documentation.md §6.1). */
    private static final URI ABOUT_BLANK = URI.create("about:blank");

    /** Standard properties that callers may not overwrite through {@code extraProperties}. */
    private static final Set<String> RESERVED_PROPERTIES = Set.of("errorCode", "timestamp", "traceId", "fieldErrors");

    private final Clock clock;

    @Autowired
    public ProblemDetailFactory() {
        this(Clock.systemUTC());
    }

    ProblemDetailFactory(Clock clock) {
        this.clock = clock;
    }

    /** Error with the code's own status and default detail. */
    public ProblemDetail create(HttpServletRequest request, ErrorCode code) {
        return create(request, code, code.status(), code.defaultDetail(), List.of());
    }

    /** Error with the code's own status and a custom, user-safe detail. */
    public ProblemDetail create(HttpServletRequest request, ErrorCode code, String detail) {
        return create(request, code, code.status(), detail, List.of());
    }

    /**
     * Full variant. {@code status} may differ from {@code code.status()} when a generic code is used for a
     * framework status that has no specific code of its own.
     */
    public ProblemDetail create(HttpServletRequest request, ErrorCode code, HttpStatusCode status, String detail,
            List<InvalidField> fieldErrors) {
        return create(request, code, status, detail, fieldErrors, Map.of());
    }

    /**
     * Full variant with optional extra top-level properties (e.g. {@code existingDocumentId} on duplicate upload).
     * Reserved standard property names are ignored so callers cannot overwrite them.
     */
    public ProblemDetail create(HttpServletRequest request, ErrorCode code, HttpStatusCode status, String detail,
            List<InvalidField> fieldErrors, Map<String, Object> extraProperties) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(ABOUT_BLANK);           // Spring Framework 7 leaves the type null (= omitted) by default
        HttpStatus resolved = HttpStatus.resolve(status.value());
        problem.setTitle(resolved != null ? resolved.getReasonPhrase() : "Error");
        problem.setInstance(instanceOf(request));
        problem.setProperty("errorCode", code.name());
        problem.setProperty("timestamp", clock.instant().toString());
        problem.setProperty("traceId", TraceIdFilter.traceIdOf(request));
        if (fieldErrors != null && !fieldErrors.isEmpty()) {
            problem.setProperty("fieldErrors", List.copyOf(fieldErrors));
        }
        if (extraProperties != null && !extraProperties.isEmpty()) {
            extraProperties.forEach((key, value) -> {
                if (key != null && value != null && !RESERVED_PROPERTIES.contains(key)) {
                    problem.setProperty(key, value);
                }
            });
        }
        return problem;
    }

    /**
     * Flat JSON representation for code that writes the response itself (outside Spring MVC). Spring MVC
     * flattens {@code ProblemDetail} properties automatically; a plain {@code JsonMapper} would nest them under
     * {@code "properties"}, so the security handlers serialise this map instead.
     */
    public Map<String, Object> toJsonMap(ProblemDetail problem) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("type", (problem.getType() != null ? problem.getType() : ABOUT_BLANK).toString());
        json.put("title", problem.getTitle());
        json.put("status", problem.getStatus());
        json.put("detail", problem.getDetail());
        if (problem.getInstance() != null) {
            json.put("instance", problem.getInstance().toString());
        }
        if (problem.getProperties() != null) {
            json.putAll(problem.getProperties());
        }
        return json;
    }

    /**
     * Path of the request the client actually made. During an ERROR dispatch the request URI is the error path
     * ({@code /error}); the container keeps the original one in a request attribute. The query string is never
     * included.
     */
    private static URI instanceOf(HttpServletRequest request) {
        Object original = request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI);
        String path = original instanceof String s ? s : request.getRequestURI();
        if (path == null || path.isEmpty()) {
            return null;
        }
        try {
            return new URI(null, null, path, null);
        } catch (URISyntaxException e) {
            return null;
        }
    }
}
