package com.documind.auth;

import com.documind.common.exception.ErrorCode;
import com.documind.user.AuthUserView;
import com.documind.user.UserRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates requests that carry {@code Authorization: Bearer <jwt>} (docs/architecture.md §2.5, §2.5.1).
 *
 * <h2>Header handling</h2>
 * <table>
 *   <tr><th>Request</th><th>Result</th></tr>
 *   <tr><td>exact {@code POST /api/v1/auth/register} or {@code /login}</td><td>not filtered at all</td></tr>
 *   <tr><td>no {@code Authorization} header</td><td>anonymous; protected paths → 401 AUTHENTICATION_REQUIRED</td></tr>
 *   <tr><td>{@code Basic ...} or any other non-Bearer scheme</td><td>ignored → anonymous (HTTP Basic is off)</td></tr>
 *   <tr><td>malformed Bearer header, more than one header, invalid JWT</td><td>401 TOKEN_INVALID</td></tr>
 *   <tr><td>valid JWT, but user missing, disabled or {@code ver ≠ token_version}</td><td>401 TOKEN_REVOKED</td></tr>
 *   <tr><td>valid JWT, active user, versions match</td><td>authenticated; authorities from the DB role</td></tr>
 * </table>
 *
 * <h2>Error handling</h2>
 * This filter runs before Spring MVC <i>and</i> before Spring Security's {@code ExceptionTranslationFilter}, so
 * neither {@code GlobalExceptionHandler} nor Spring Security would see its exceptions. It therefore catches
 * {@link TokenAuthenticationException} itself and calls the configured {@link AuthenticationEntryPoint}, which
 * writes the {@code ProblemDetail}. Only that exception is caught: a database failure during the user lookup is
 * not an authentication problem and propagates unchanged (→ 500 via the {@code /error} controller), and
 * {@code chain.doFilter} is outside the {@code try}, so errors further down are never mistaken for token errors.
 *
 * <p>Not a {@code @Component}: Spring Boot registers every {@code Filter} bean as a servlet filter as well, which
 * would run it twice. {@code SecurityConfig} creates it and adds it to the API filter chain. It keeps
 * {@link OncePerRequestFilter}'s default of skipping ERROR dispatches, so an error dispatch never authenticates
 * (or queries the database) a second time.
 */
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationFilter.class);

    private static final String BEARER = "Bearer";
    /** RFC 6750 {@code b64token}; a compact JWT only uses a subset of it. No spaces allowed inside. */
    private static final Pattern B64_TOKEN = Pattern.compile("[A-Za-z0-9\\-._~+/]+=*");

    private final JwtService jwtService;
    private final UserRepository users;
    private final AuthenticationEntryPoint authenticationEntryPoint;
    private final SecurityContextHolderStrategy securityContextHolderStrategy =
            SecurityContextHolder.getContextHolderStrategy();

    public JwtAuthenticationFilter(JwtService jwtService, UserRepository users,
            AuthenticationEntryPoint authenticationEntryPoint) {
        this.jwtService = jwtService;
        this.users = users;
        this.authenticationEntryPoint = authenticationEntryPoint;
    }

    /** Only the two exact public endpoints are skipped (same matcher objects as the {@code permitAll} rule). */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return AuthEndpoints.REGISTER.matches(request) || AuthEndpoints.LOGIN.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication;
        try {
            authentication = authenticate(request);
        } catch (TokenAuthenticationException e) {
            securityContextHolderStrategy.clearContext();
            log.info("Rejected bearer token ({}): {}", e.errorCode(), e.getMessage());
            authenticationEntryPoint.commence(request, response, e);
            return;                                          // stop: the 401 has been written
        }
        if (authentication != null) {
            SecurityContext context = securityContextHolderStrategy.createEmptyContext();
            context.setAuthentication(authentication);
            securityContextHolderStrategy.setContext(context);
        }
        chain.doFilter(request, response);                   // deliberately outside the try
    }

    /**
     * @return the authentication, or {@code null} to continue anonymously (no header, or a non-Bearer scheme)
     * @throws TokenAuthenticationException for every token problem; other exceptions propagate unchanged
     */
    private Authentication authenticate(HttpServletRequest request) {
        String token = bearerToken(request);
        if (token == null) {
            return null;
        }
        JwtService.DecodedToken decoded = jwtService.decode(token);

        AuthUserView user = users.findAuthViewById(decoded.userId())
                .orElseThrow(() -> revoked("user no longer exists"));
        if (!user.enabled()) {
            throw revoked("user is disabled");
        }
        if (user.tokenVersion() != decoded.tokenVersion()) {
            throw revoked("token version is outdated");
        }

        AuthenticatedUser principal = new AuthenticatedUser(user.id(), user.email(), user.role());
        List<SimpleGrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_" + user.role().name()));
        return UsernamePasswordAuthenticationToken.authenticated(principal, null, authorities);
    }

    /**
     * Extracts the token from the {@code Authorization} header.
     *
     * @return the token, or {@code null} if there is no header or the scheme isn't Bearer
     * @throws TokenAuthenticationException for a malformed Bearer header or more than one header
     */
    private static String bearerToken(HttpServletRequest request) {
        List<String> headers = Collections.list(request.getHeaders(HttpHeaders.AUTHORIZATION));
        if (headers.isEmpty()) {
            return null;
        }
        if (headers.size() > 1) {
            throw invalid("more than one Authorization header");
        }
        String header = headers.getFirst().strip();
        int space = indexOfWhitespace(header);
        String scheme = space < 0 ? header : header.substring(0, space);
        if (!BEARER.equalsIgnoreCase(scheme)) {
            return null;                                     // Basic or another scheme: not ours, stay anonymous
        }
        String credentials = space < 0 ? "" : header.substring(space).strip();
        if (!B64_TOKEN.matcher(credentials).matches()) {
            throw invalid("malformed Bearer header");
        }
        return credentials;
    }

    private static int indexOfWhitespace(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isWhitespace(value.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    private static TokenAuthenticationException invalid(String reason) {
        return new TokenAuthenticationException(ErrorCode.TOKEN_INVALID, reason);
    }

    private static TokenAuthenticationException revoked(String reason) {
        return new TokenAuthenticationException(ErrorCode.TOKEN_REVOKED, reason);
    }
}
