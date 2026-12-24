package com.chaos.authorization.oidc;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.authorization.grant.LoginUserAuthenticationToken;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

class AuthorizationEndpointPrincipalFilterTest {

    private final List<AuthorizationEndpointPrincipalResolver.Endpoint> resolved = new ArrayList<>();

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void shouldAuthenticateAuthorizationRequestFromResolver() throws Exception {
        AuthorizationEndpointPrincipal principal =
                new AuthorizationEndpointPrincipal(OidcTestFixtures.ALICE, "sid-1", Instant.now());
        AuthorizationEndpointPrincipalFilter filter = filter(Optional.of(principal));
        AtomicReference<Authentication> seen = new AtomicReference<>();
        AtomicReference<Optional<AuthorizationEndpointPrincipal>> current = new AtomicReference<>();

        filter.doFilter(new MockHttpServletRequest("GET", "/oauth2/authorize"), new MockHttpServletResponse(),
                (request, response) -> {
                    seen.set(SecurityContextHolder.getContext().getAuthentication());
                    current.set(AuthorizationEndpointPrincipalFilter.current());
                });

        assertThat(seen.get()).isInstanceOf(LoginUserAuthenticationToken.class);
        assertThat(seen.get().getName()).isEqualTo("1001");
        assertThat(current.get()).contains(principal);
        assertThat(AuthorizationEndpointPrincipalFilter.current()).isEmpty();
        assertThat(resolved).containsExactly(AuthorizationEndpointPrincipalResolver.Endpoint.AUTHORIZATION);
    }

    @Test
    void shouldLeaveRequestUnauthenticatedWhenResolverReturnsEmptyOrFails() throws Exception {
        AtomicReference<Authentication> seen = new AtomicReference<>();
        filter(Optional.empty()).doFilter(
                new MockHttpServletRequest("GET", "/connect/logout"), new MockHttpServletResponse(),
                (request, response) -> seen.set(SecurityContextHolder.getContext().getAuthentication()));
        assertThat(seen.get()).isNull();
        assertThat(resolved).containsExactly(AuthorizationEndpointPrincipalResolver.Endpoint.LOGOUT);

        AuthorizationEndpointPrincipalFilter failing = new AuthorizationEndpointPrincipalFilter(
                (request, endpoint) -> {
                    throw new IllegalStateException("redis down");
                }, "/oauth2/authorize", "/connect/logout");
        failing.doFilter(new MockHttpServletRequest("GET", "/oauth2/authorize"), new MockHttpServletResponse(),
                (request, response) -> seen.set(SecurityContextHolder.getContext().getAuthentication()));
        assertThat(seen.get()).isNull();
    }

    @Test
    void shouldSkipOtherEndpointsAndKeepExistingAuthentication() throws Exception {
        AuthorizationEndpointPrincipalFilter filter =
                filter(Optional.of(AuthorizationEndpointPrincipal.of(OidcTestFixtures.ALICE)));

        filter.doFilter(new MockHttpServletRequest("POST", "/oauth2/token"), new MockHttpServletResponse(),
                (request, response) -> { });
        assertThat(resolved).isEmpty();

        TestingAuthenticationToken existing = new TestingAuthenticationToken("bob", "n/a", "ROLE_user");
        SecurityContextHolder.getContext().setAuthentication(existing);
        AtomicReference<Authentication> seen = new AtomicReference<>();
        filter.doFilter(new MockHttpServletRequest("GET", "/oauth2/authorize"), new MockHttpServletResponse(),
                (request, response) -> seen.set(SecurityContextHolder.getContext().getAuthentication()));
        assertThat(seen.get()).isSameAs(existing);
        assertThat(resolved).isEmpty();
    }

    private AuthorizationEndpointPrincipalFilter filter(Optional<AuthorizationEndpointPrincipal> principal) {
        return new AuthorizationEndpointPrincipalFilter((request, endpoint) -> {
            resolved.add(endpoint);
            return principal;
        }, "/oauth2/authorize", "/connect/logout");
    }
}
