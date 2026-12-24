package com.documind.common.security;

import com.documind.auth.TokenAuthenticationException;
import com.documind.common.exception.ErrorCode;
import com.documind.common.exception.ProblemDetailFactory;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;

/**
 * Writes every security-layer {@code 401} as a {@code ProblemDetail}:
 * <ul>
 *   <li>a {@link TokenAuthenticationException} from the JWT filter keeps its own code ({@code TOKEN_INVALID} or
 *       {@code TOKEN_REVOKED});</li>
 *   <li>any other {@link AuthenticationException} (an anonymous request reaching a protected path, reported by
 *       Spring Security's {@code ExceptionTranslationFilter}) is {@code AUTHENTICATION_REQUIRED}.</li>
 * </ul>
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
        ErrorCode code = authException instanceof TokenAuthenticationException token
                ? token.errorCode()
                : ErrorCode.AUTHENTICATION_REQUIRED;
        writer.write(request, response, problems.create(request, code));
    }
}
