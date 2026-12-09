package com.chaos.authorization.kickout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditEvent;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.authorization.core.ChaosAuthorizationProperties;
import com.chaos.authorization.grant.ChaosAuthorizationGrantTypes;
import com.chaos.authorization.session.AuthorizationLoginContext;
import com.chaos.security.api.auth.ChaosJwtClaims;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.token.JwtRevocationService;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

/**
 * {@link IndexedAuthorizationKickoutService} 单元测试。
 */
class IndexedAuthorizationKickoutServiceTest {

    private final LoginUser user = new LoginUser("1001", "alice", "tenant-a", Set.of("user"), Set.of());

    private final RegisteredClient client = RegisteredClient.withId("client-1")
            .clientId("chaos-client")
            .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
            .build();

    @Test
    void shouldSkipWhenDisabled() {
        OAuth2AuthorizationService authService = mock(OAuth2AuthorizationService.class);
        AuthorizationSessionRegistry registry = mock(AuthorizationSessionRegistry.class);
        ChaosAuthorizationProperties properties = new ChaosAuthorizationProperties();
        properties.getKickout().setEnabled(false);

        IndexedAuthorizationKickoutService service = new IndexedAuthorizationKickoutService(
                authService, registry, mock(JwtRevocationService.class), properties, event -> { });
        service.kickout(user, client, AuthorizationLoginContext.empty());
        service.record(user, client, mock(OAuth2Authorization.class), AuthorizationLoginContext.empty());

        verifyNoInteractions(authService, registry);
    }

    @Test
    void shouldKickoutAcrossScopesAndCleanStaleSessions() {
        OAuth2AuthorizationService authService = mock(OAuth2AuthorizationService.class);
        AuthorizationSessionRegistry registry = mock(AuthorizationSessionRegistry.class);
        JwtRevocationService revocationService = mock(JwtRevocationService.class);
        List<AuditEvent> events = new ArrayList<>();
        AuditEventPublisher publisher = events::add;

        ChaosAuthorizationProperties properties = new ChaosAuthorizationProperties();
        properties.getKickout().setEnabled(true);
        properties.getKickout().setScope(ChaosAuthorizationProperties.Scope.GLOBAL);

        AuthorizationSession active = new AuthorizationSession(
                "auth-1", "1001", "client-1", "jti-1", Instant.now().plusSeconds(120),
                "password", "dev-1", "10.0.0.1", "ua");
        AuthorizationSession stale = new AuthorizationSession(
                "stale-1", "1001", "client-1", "jti-2", Instant.now().plusSeconds(120),
                "password", "dev-2", "10.0.0.2", "ua");

        OAuth2Authorization auth = OAuth2Authorization.withRegisteredClient(client)
                .id("auth-1")
                .principalName("1001")
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .build();

        when(registry.findByPrincipal("1001")).thenReturn(Set.of(active, stale));
        when(authService.findById("auth-1")).thenReturn(auth);
        when(authService.findById("stale-1")).thenReturn(null);

        IndexedAuthorizationKickoutService service = new IndexedAuthorizationKickoutService(
                authService, registry, revocationService, properties, publisher);
        service.kickout(user, client, null);
        service.record(user, client, auth, null);

        verify(authService).remove(auth);
        verify(registry).remove(auth);
        verify(registry).remove(stale);
        verify(registry).save(auth);
        verify(revocationService).revoke(eq("jti-2"), any(Duration.class));
        assertThat(events).singleElement().satisfies(event ->
                assertThat(event.action()).isEqualTo(AuditAction.AUTH_SESSION_KICKOUT));

        properties.getKickout().setScope(ChaosAuthorizationProperties.Scope.DEVICE);
        service.kickout(user, client, new AuthorizationLoginContext("password", "dev-1", "10.0.0.1", "ua"));
        verify(registry).findByPrincipalClientAndDevice("1001", "client-1", "dev-1");

        properties.getKickout().setScope(ChaosAuthorizationProperties.Scope.CLIENT);
        service.kickout(user, client, new AuthorizationLoginContext("password", "", "10.0.0.1", "ua"));
        verify(registry).findByPrincipalAndClient("1001", "client-1");
    }

    @Test
    void shouldNotKickoutSameUserIdInAnotherTenant() {
        InMemoryOAuth2AuthorizationService authService =
                new InMemoryOAuth2AuthorizationService();
        InMemoryAuthorizationSessionRegistry registry = new InMemoryAuthorizationSessionRegistry();
        ChaosAuthorizationProperties properties = new ChaosAuthorizationProperties();
        properties.getKickout().setEnabled(true);
        properties.getKickout().setScope(ChaosAuthorizationProperties.Scope.GLOBAL);

        OAuth2Authorization tenantAAuth = OAuth2Authorization.withRegisteredClient(client)
                .id("auth-tenant-a")
                .principalName("1001")
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .attribute(ChaosJwtClaims.TENANT_ID, "tenant-a")
                .build();
        OAuth2Authorization tenantBAuth = OAuth2Authorization.withRegisteredClient(client)
                .id("auth-tenant-b")
                .principalName("1001")
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .attribute(ChaosJwtClaims.TENANT_ID, "tenant-b")
                .build();
        authService.save(tenantAAuth);
        authService.save(tenantBAuth);
        registry.save(tenantAAuth);
        registry.save(tenantBAuth);

        IndexedAuthorizationKickoutService service = new IndexedAuthorizationKickoutService(
                authService, registry, mock(JwtRevocationService.class), properties, event -> { });
        service.kickout(user, client, AuthorizationLoginContext.empty());

        assertThat(authService.findById("auth-tenant-a")).isNull();
        assertThat(authService.findById("auth-tenant-b")).isNotNull();
    }

    /**
     * 新授权保存后再互踢时，必须跳过刚签发的授权。
     */
    @Test
    void shouldRetainNewlyIssuedAuthorization() {
        InMemoryAuthorizationSessionRegistry registry = new InMemoryAuthorizationSessionRegistry();
        InMemoryOAuth2AuthorizationService authService =
                new InMemoryOAuth2AuthorizationService();
        ChaosAuthorizationProperties properties = new ChaosAuthorizationProperties();
        properties.getKickout().setEnabled(true);
        properties.getKickout().setScope(ChaosAuthorizationProperties.Scope.GLOBAL);
        OAuth2Authorization old = authorization("old-auth");
        OAuth2Authorization fresh = authorization("new-auth");
        authService.save(old);
        authService.save(fresh);
        registry.save(old);
        registry.save(fresh);
        IndexedAuthorizationKickoutService service = new IndexedAuthorizationKickoutService(
                authService, registry, mock(JwtRevocationService.class), properties, event -> { });

        service.kickout(user, client, AuthorizationLoginContext.empty(), "new-auth");

        assertThat(authService.findById("old-auth")).isNull();
        assertThat(authService.findById("new-auth")).isNotNull();
    }

    /**
     * 同一用户并发登录：两次登录都先保存再互踢，较旧的登录不能踢掉较新的登录，最终只保留最新的一个。
     */
    @Test
    void shouldKeepNewestAuthorizationWhenConcurrentLoginsKickEachOther() {
        InMemoryAuthorizationSessionRegistry registry = new InMemoryAuthorizationSessionRegistry();
        InMemoryOAuth2AuthorizationService authService = new InMemoryOAuth2AuthorizationService();
        ChaosAuthorizationProperties properties = new ChaosAuthorizationProperties();
        properties.getKickout().setEnabled(true);
        properties.getKickout().setScope(ChaosAuthorizationProperties.Scope.GLOBAL);
        Instant now = Instant.parse("2026-06-01T00:00:00Z");
        OAuth2Authorization loginA = issuedAuthorization("login-a", now);
        OAuth2Authorization loginB = issuedAuthorization("login-b", now.plusMillis(5));
        authService.save(loginA);
        authService.save(loginB);
        registry.save(loginA);
        registry.save(loginB);
        IndexedAuthorizationKickoutService service = new IndexedAuthorizationKickoutService(
                authService, registry, mock(JwtRevocationService.class), properties, event -> { });

        service.kickout(user, client, AuthorizationLoginContext.empty(), "login-a");
        service.kickout(user, client, AuthorizationLoginContext.empty(), "login-b");

        assertThat(authService.findById("login-a")).isNull();
        assertThat(authService.findById("login-b")).isNotNull();
    }

    /**
     * 签发时间相同时按授权 ID 排出唯一顺序，两次互踢结果一致，不会两个都被撤销。
     */
    @Test
    void shouldBreakIssuedAtTiesByAuthorizationId() {
        Instant now = Instant.parse("2026-06-01T00:00:00Z");
        OAuth2Authorization first = issuedAuthorization("auth-1", now);
        OAuth2Authorization second = issuedAuthorization("auth-2", now);

        assertThat(AuthorizationRecency.supersededBy(first, second)).isTrue();
        assertThat(AuthorizationRecency.supersededBy(second, first)).isFalse();
        assertThat(AuthorizationRecency.supersededBy(second, second)).isFalse();
        assertThat(AuthorizationRecency.supersededBy(authorization("legacy"), second)).isTrue();
        assertThat(AuthorizationRecency.supersededBy(second, null)).isTrue();
    }

    private OAuth2Authorization issuedAuthorization(String id, Instant issuedAt) {
        return OAuth2Authorization.from(authorization(id))
                .accessToken(new org.springframework.security.oauth2.core.OAuth2AccessToken(
                        org.springframework.security.oauth2.core.OAuth2AccessToken.TokenType.BEARER,
                        "token-" + id, issuedAt, issuedAt.plus(Duration.ofMinutes(30))))
                .build();
    }

    private OAuth2Authorization authorization(String id) {
        return OAuth2Authorization.withRegisteredClient(client)
                .id(id)
                .principalName("1001")
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .attribute(ChaosJwtClaims.TENANT_ID, "tenant-a")
                .build();
    }
}
