package com.documind.common.security;

import com.documind.common.exception.ProblemDetailFactory;
import com.documind.common.web.TraceIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes a {@code ProblemDetail} straight to the servlet response. Needed by the Spring Security handlers, which
 * run in the filter chain, before Spring MVC and its message converters.
 */
@Component
public class ProblemDetailResponseWriter {

    private final ProblemDetailFactory problems;
    private final JsonMapper jsonMapper;

    public ProblemDetailResponseWriter(ProblemDetailFactory problems, JsonMapper jsonMapper) {
        this.problems = problems;
        this.jsonMapper = jsonMapper;
    }

    public void write(HttpServletRequest request, HttpServletResponse response, ProblemDetail problem)
            throws IOException {
        if (response.isCommitted()) {
            return;                                          // too late to change status or body
        }
        response.setStatus(problem.getStatus());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader(TraceIdFilter.TRACE_ID_HEADER, TraceIdFilter.traceIdOf(request));
        jsonMapper.writeValue(response.getOutputStream(), problems.toJsonMap(problem));
    }
}
