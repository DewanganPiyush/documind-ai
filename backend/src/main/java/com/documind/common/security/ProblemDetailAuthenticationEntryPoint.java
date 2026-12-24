package com.documind.common.security;

import com.documind.common.exception.ErrorCode;
import com.documind.common.exception.ProblemDetailFactory;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;

/**
 * Writes every security-layer {@code 401} as a {@code ProblemDetail}. Spring Security calls it when an
 * anonymous request reaches a protected path ({@code AUTHENTICATION_REQUIRED}).
 *
 * <p>The response is written directly (no {@code sendError}), so it never triggers an ERROR dispatch and keeps
 * its specific error code.
 */
@Component
public class ProblemDetailAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private final ProblemDetailFactory problems;
    private final ProblemDetailResponseWriter writer;

    public ProblemDetailAuthenticationEntryPoint(ProblemDetailFactory problems, ProblemDetailResponseWriter writer) {
        this.problems = problems;
        this.writer = writer;
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
            AuthenticationException authException) throws IOException {
        writer.write(request, response, problems.create(request, ErrorCode.AUTHENTICATION_REQUIRED));
    }
}
