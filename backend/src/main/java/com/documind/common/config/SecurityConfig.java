package com.documind.common.config;

import com.documind.auth.AuthEndpoints;
import com.documind.auth.JwtAuthenticationFilter;
import com.documind.auth.JwtService;
import com.documind.common.security.ProblemDetailAccessDeniedHandler;
import com.documind.common.security.ProblemDetailAuthenticationEntryPoint;
import com.documind.user.UserRepository;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.security.web.header.writers.StaticHeadersWriter;

/**
 * Baseline security (Phase 2): stateless, Actuator allowlist with deny-by-default, CSP and security headers.
 * Phase 3a: every security error is a {@code ProblemDetail} (401 via {@link ProblemDetailAuthenticationEntryPoint},
 * 403 via {@link ProblemDetailAccessDeniedHandler}), and bearer tokens are authenticated by
 * {@link JwtAuthenticationFilter} with a {@code token_version} check against the database (§2.5.1).
 * See docs/architecture.md, §2.5.2 and §2.5.3.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    static final String API_CSP = "default-src 'none'; frame-ancestors 'none'";
    static final String SWAGGER_CSP =
            "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; frame-ancestors 'none'";
    static final String PERMISSIONS_POLICY = "camera=(), microphone=(), geolocation=()";

    private static final String[] SWAGGER_PATHS =
            {"/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs", "/v3/api-docs/**"};

    /**
     * Swagger UI and the OpenAPI document. Only registered when {@code springdoc.api-docs.enabled=true}, so only
     * enabled Swagger endpoints receive the looser CSP Swagger UI needs. When disabled, these paths fall through
     * to {@link #apiSecurityFilterChain}'s {@code denyAll()} with {@link #API_CSP} and {@code ProblemDetail}.
     */
    @Bean
    @Order(1)
    @ConditionalOnProperty(name = "springdoc.api-docs.enabled", havingValue = "true", matchIfMissing = true)
    SecurityFilterChain swaggerSecurityFilterChain(HttpSecurity http) throws Exception {
        http.securityMatcher(SWAGGER_PATHS)
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .headers(headers -> headers
                        .contentSecurityPolicy(csp -> csp.policyDirectives(SWAGGER_CSP))
                        .referrerPolicy(r -> r.policy(ReferrerPolicy.NO_REFERRER))
                        .frameOptions(f -> f.deny())
                        .addHeaderWriter(new StaticHeadersWriter("Permissions-Policy", PERMISSIONS_POLICY)));
        return http.build();
    }

    /** Everything else: the REST API and Actuator. */
    @Bean
    @Order(2)
    SecurityFilterChain apiSecurityFilterChain(HttpSecurity http,
            ProblemDetailAuthenticationEntryPoint authenticationEntryPoint,
            ProblemDetailAccessDeniedHandler accessDeniedHandler,
            JwtService jwtService, UserRepository users,
            @Value("${springdoc.api-docs.enabled:true}") boolean swaggerEnabled) throws Exception {
        // Created here, not as a @Component: Boot would also register a Filter bean as a plain servlet filter.
        // Placed before UsernamePasswordAuthenticationFilter, i.e. before AnonymousAuthenticationFilter and
        // ExceptionTranslationFilter, the usual slot for token filters.
        JwtAuthenticationFilter jwtFilter = new JwtAuthenticationFilter(jwtService, users, authenticationEntryPoint);
        http.addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class);
        http.csrf(AbstractHttpConfigurer::disable)               // stateless bearer tokens, no cookies
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .headers(headers -> headers
                        .contentSecurityPolicy(csp -> csp.policyDirectives(API_CSP))
                        .referrerPolicy(r -> r.policy(ReferrerPolicy.NO_REFERRER))
                        .frameOptions(f -> f.deny())
                        .addHeaderWriter(new StaticHeadersWriter("Permissions-Policy", PERMISSIONS_POLICY)))
                .authorizeHttpRequests(auth -> {
                    auth
                        // The container's ERROR dispatch to /error must not be blocked, otherwise an unexpected
                        // error of an anonymous request would turn into a misleading 401. Matching by dispatcher
                        // type (not by path) keeps a normal REQUEST to /error protected like any other path.
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        // Actuator: explicit allowlist, independent of the exposure configuration
                        .requestMatchers("/actuator/health", "/actuator/health/liveness",
                                "/actuator/health/readiness").permitAll()
                        .requestMatchers("/actuator/info", "/actuator/metrics", "/actuator/metrics/**")
                                .hasRole("ADMIN")
                        .requestMatchers("/actuator", "/actuator/**").denyAll()
                        // Exactly POST /api/v1/auth/register and POST /api/v1/auth/login (method and path)
                        .requestMatchers(AuthEndpoints.REGISTER, AuthEndpoints.LOGIN).permitAll();
                    if (!swaggerEnabled) {
                        auth.requestMatchers(SWAGGER_PATHS).denyAll();
                    }
                    auth.anyRequest().authenticated();
                })
                .exceptionHandling(e -> e
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler));
        return http.build();
    }
}
