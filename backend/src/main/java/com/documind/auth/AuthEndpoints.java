package com.documind.auth;

import org.springframework.http.HttpMethod;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * The public authentication endpoints, defined once.
 *
 * <p>The request matchers are exact: method <b>and</b> path must match ({@code GET /api/v1/auth/login} or
 * {@code POST /api/v1/auth/login/} do not). {@code SecurityConfig} uses them for {@code permitAll}, and the JWT
 * filter (next steps) uses the same objects to skip token processing, so the two lists can't drift apart.
 */
public final class AuthEndpoints {

    public static final String BASE_PATH = "/api/v1/auth";
    public static final String REGISTER_PATH = BASE_PATH + "/register";
    public static final String LOGIN_PATH = BASE_PATH + "/login";

    public static final RequestMatcher REGISTER =
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, REGISTER_PATH);
    public static final RequestMatcher LOGIN =
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, LOGIN_PATH);

    private AuthEndpoints() {
    }
}
