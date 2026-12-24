package com.documind.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.documind.common.exception.ErrorCode;
import com.documind.user.AuthUserView;
import com.documind.user.Role;
import com.documind.user.UserRepository;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.RequestDispatcher;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.AuthenticationEntryPoint;

/** Every branch of the Authorization-header matrix and the error routing, without Spring or a database. */
class JwtAuthenticationFilterTest {

    private static final UUID USER_ID = UUID.fromString("7b1e2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d");
    private static final String TOKEN = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ4In0.c2lnbmF0dXJl";

    private final JwtService jwtService = mock(JwtService.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AuthenticationEntryPoint entryPoint = mock(AuthenticationEntryPoint.class);
    private final JwtAuthenticationFilter filter = new JwtAuthenticationFilter(jwtService, users, entryPoint);

    private final FilterChain chain = mock(FilterChain.class);
    private final AtomicReference<Authentication> authenticationInChain = new AtomicReference<>();
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    JwtAuthenticationFilterTest() throws Exception {
        doAnswer(invocation -> {
            authenticationInChain.set(SecurityContextHolder.getContext().getAuthentication());
            return null;
        }).when(chain).doFilter(any(), any());
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    // --- anonymous (no token processing) ----------------------------------------------------------------------

    @Test
    void withoutAuthorizationHeaderTheRequestContinuesAnonymously() throws Exception {
        filter.doFilter(get("/api/v1/users/me"), response, chain);

        assertContinuedAnonymously();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Basic dXNlcjpwYXNz", "Digest username=\"x\"", "Bearerxyz", ""})
    void otherSchemesAreIgnoredAndTheRequestContinuesAnonymously(String header) throws Exception {
        filter.doFilter(get("/api/v1/users/me", header), response, chain);

        assertContinuedAnonymously();
    }

    // --- TOKEN_INVALID ----------------------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {"Bearer", "Bearer ", "Bearer    ", "Bearer a b", "Bearer abc!def", "Bearer " + TOKEN + " x"})
    void aMalformedBearerHeaderIsTokenInvalid(String header) throws Exception {
        filter.doFilter(get("/api/v1/users/me", header), response, chain);

        assertRejectedWith(ErrorCode.TOKEN_INVALID);
        verifyNoInteractions(jwtService);
    }

    @Test
    void moreThanOneAuthorizationHeaderIsTokenInvalid() throws Exception {
        MockHttpServletRequest request = get("/api/v1/users/me");
        request.addHeader("Authorization", "Bearer " + TOKEN);
        request.addHeader("Authorization", "Basic dXNlcjpwYXNz");

        filter.doFilter(request, response, chain);

        assertRejectedWith(ErrorCode.TOKEN_INVALID);
    }

    @Test
    void aTokenRejectedByJwtServiceIsRoutedToTheEntryPointUnchanged() throws Exception {
        TokenAuthenticationException rejected = new TokenAuthenticationException(ErrorCode.TOKEN_INVALID, "expired");
        when(jwtService.decode(TOKEN)).thenThrow(rejected);

        filter.doFilter(get("/api/v1/users/me", "Bearer " + TOKEN), response, chain);

        verify(entryPoint).commence(any(), any(), org.mockito.ArgumentMatchers.same(rejected));
        verify(chain, never()).doFilter(any(), any());
        verifyNoInteractions(users);
    }

    // --- TOKEN_REVOKED ----------------------------------------------------------------------------------------

    @Test
    void aTokenForADeletedUserIsRevoked() throws Exception {
        validToken(0);
        when(users.findAuthViewById(USER_ID)).thenReturn(Optional.empty());

        filter.doFilter(get("/api/v1/users/me", "Bearer " + TOKEN), response, chain);

        assertRejectedWith(ErrorCode.TOKEN_REVOKED);
    }

    @Test
    void aTokenForADisabledUserIsRevoked() throws Exception {
        validToken(0);
        when(users.findAuthViewById(USER_ID)).thenReturn(Optional.of(view(Role.USER, false, 0)));

        filter.doFilter(get("/api/v1/users/me", "Bearer " + TOKEN), response, chain);

        assertRejectedWith(ErrorCode.TOKEN_REVOKED);
    }

    @Test
    void aTokenWithAnOutdatedVersionIsRevoked() throws Exception {
        validToken(0);
        when(users.findAuthViewById(USER_ID)).thenReturn(Optional.of(view(Role.USER, true, 1)));

        filter.doFilter(get("/api/v1/users/me", "Bearer " + TOKEN), response, chain);

        assertRejectedWith(ErrorCode.TOKEN_REVOKED);
    }

    // --- success ----------------------------------------------------------------------------------------------

    @Test
    void aValidTokenAuthenticatesWithTheRoleFromTheDatabase() throws Exception {
        validToken(3);
        when(users.findAuthViewById(USER_ID)).thenReturn(Optional.of(view(Role.ADMIN, true, 3)));

        filter.doFilter(get("/api/v1/users/me", "Bearer " + TOKEN), response, chain);

        verify(chain).doFilter(any(), any());
        verifyNoInteractions(entryPoint);
        Authentication authentication = authenticationInChain.get();
        assertThat(authentication.isAuthenticated()).isTrue();
        assertThat(authentication.getPrincipal())
                .isEqualTo(new AuthenticatedUser(USER_ID, "user@example.com", Role.ADMIN));
        assertThat(authentication.getName()).isEqualTo(USER_ID.toString());
        assertThat(authentication.getAuthorities()).extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_ADMIN");
        assertThat(authentication.getCredentials()).isNull();
    }

    @Test
    void theBearerSchemeIsCaseInsensitive() throws Exception {
        validToken(0);
        when(users.findAuthViewById(USER_ID)).thenReturn(Optional.of(view(Role.USER, true, 0)));

        filter.doFilter(get("/api/v1/users/me", "bearer   " + TOKEN), response, chain);

        verify(jwtService).decode(TOKEN);
        assertThat(authenticationInChain.get()).isNotNull();
    }

    // --- failures that are not authentication problems --------------------------------------------------------

    @Test
    void aDatabaseFailurePropagatesAndIsNeverTurnedInto401() {
        validToken(0);
        DataAccessResourceFailureException dbDown = new DataAccessResourceFailureException("connection refused");
        when(users.findAuthViewById(USER_ID)).thenThrow(dbDown);

        assertThatThrownBy(() -> filter.doFilter(get("/api/v1/users/me", "Bearer " + TOKEN), response, chain))
                .isSameAs(dbDown);
        verifyNoInteractions(entryPoint);
        assertThat(response.getStatus()).isEqualTo(200);         // nothing written by the filter
    }

    @Test
    void exceptionsFromTheRestOfTheChainAreNotTreatedAsAuthenticationFailures() throws Exception {
        validToken(0);
        when(users.findAuthViewById(USER_ID)).thenReturn(Optional.of(view(Role.USER, true, 0)));
        TokenAuthenticationException downstream =
                new TokenAuthenticationException(ErrorCode.TOKEN_INVALID, "thrown further down the chain");
        doThrow(downstream).when(chain).doFilter(any(), any());

        assertThatThrownBy(() -> filter.doFilter(get("/api/v1/users/me", "Bearer " + TOKEN), response, chain))
                .isSameAs(downstream);
        verifyNoInteractions(entryPoint);
    }

    // --- skip list and ERROR dispatch -------------------------------------------------------------------------

    @Test
    void onlyTheExactPostRegisterAndLoginRequestsAreSkipped() {
        assertThat(filter.shouldNotFilter(request("POST", "/api/v1/auth/register"))).isTrue();
        assertThat(filter.shouldNotFilter(request("POST", "/api/v1/auth/login"))).isTrue();

        assertThat(filter.shouldNotFilter(request("GET", "/api/v1/auth/login"))).isFalse();
        assertThat(filter.shouldNotFilter(request("POST", "/api/v1/auth/login/"))).isFalse();
        assertThat(filter.shouldNotFilter(request("POST", "/api/v1/auth/login/extra"))).isFalse();
        assertThat(filter.shouldNotFilter(request("POST", "/api/v1/auth/logout"))).isFalse();
        assertThat(filter.shouldNotFilter(request("GET", "/api/v1/users/me"))).isFalse();
    }

    @Test
    void aBrokenTokenOnTheLoginEndpointIsIgnored() throws Exception {
        MockHttpServletRequest login = request("POST", "/api/v1/auth/login");
        login.addHeader("Authorization", "Bearer a b");

        filter.doFilter(login, response, chain);

        assertContinuedAnonymously();
    }

    @Test
    void anErrorDispatchIsNotAuthenticatedAgain() throws Exception {
        MockHttpServletRequest error = get("/error", "Bearer " + TOKEN);
        error.setDispatcherType(DispatcherType.ERROR);
        error.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/api/v1/users/me");

        filter.doFilter(error, response, chain);

        verify(chain).doFilter(any(), any());
        verifyNoInteractions(jwtService, users, entryPoint);
    }

    // --- helpers ----------------------------------------------------------------------------------------------

    private void validToken(int version) {
        when(jwtService.decode(TOKEN)).thenReturn(new JwtService.DecodedToken(USER_ID, version, "jti"));
    }

    private static AuthUserView view(Role role, boolean enabled, int version) {
        return new AuthUserView(USER_ID, "user@example.com", role, enabled, version);
    }

    private void assertContinuedAnonymously() throws Exception {
        verify(chain).doFilter(any(), any());
        assertThat(authenticationInChain.get()).isNull();
        verifyNoInteractions(jwtService, users, entryPoint);
    }

    private void assertRejectedWith(ErrorCode code) throws Exception {
        ArgumentCaptor<AuthenticationException> captor = ArgumentCaptor.forClass(AuthenticationException.class);
        verify(entryPoint).commence(any(), any(), captor.capture());
        assertThat(captor.getValue()).isInstanceOf(TokenAuthenticationException.class);
        assertThat(((TokenAuthenticationException) captor.getValue()).errorCode()).isEqualTo(code);
        verify(chain, never()).doFilter(any(), any());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    private static MockHttpServletRequest get(String path, String authorization) {
        MockHttpServletRequest request = get(path);
        request.addHeader("Authorization", authorization);
        return request;
    }

    private static MockHttpServletRequest get(String path) {
        return request("GET", path);
    }

    private static MockHttpServletRequest request(String method, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setServletPath(path);
        return request;
    }
}
