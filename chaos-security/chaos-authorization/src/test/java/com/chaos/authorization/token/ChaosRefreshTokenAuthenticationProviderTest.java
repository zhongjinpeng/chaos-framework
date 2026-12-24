package com.chaos.authorization.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.audit.AuditEvent;
import com.chaos.authorization.core.ChaosAuthorizationProperties;
import com.chaos.authorization.core.ChaosAuthorizationUserService;
import com.chaos.authorization.grant.ChaosAuthorizationGrantTypes;
import com.chaos.authorization.grant.LoginUserAuthenticationToken;
import com.chaos.authorization.kickout.InMemoryAuthorizationSessionRegistry;
import com.chaos.security.api.auth.ChaosJwtClaims;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.test.audit.CapturingAuditEventPublisher;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2RefreshTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContext;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContextHolder;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;

/**
 * Refresh token 增强 Provider 测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class ChaosRefreshTokenAuthenticationProviderTest {

    @AfterEach
    void resetContext() {
        AuthorizationServerContextHolder.resetContext();
    }

    /**
     * refresh token 找不到时应记录重放嫌疑审计。
     */
    @Test
    void shouldAuditReplayWhenRefreshTokenNotFound() {
        CapturingAuditEventPublisher publisher = new CapturingAuditEventPublisher();
        ChaosRefreshTokenAuthenticationProvider provider = new ChaosRefreshTokenAuthenticationProvider(
                new InMemoryOAuth2AuthorizationService(),
                unsupportedTokenGenerator(),
                new InMemoryAuthorizationSessionRegistry(),
                publisher,
                new ChaosAuthorizationProperties()
        );
        OAuth2RefreshTokenAuthenticationToken token =
                new OAuth2RefreshTokenAuthenticationToken("missing-refresh-token", clientPrincipal(), null, null);

        assertThatThrownBy(() -> provider.authenticate(token))
                .isInstanceOf(OAuth2AuthenticationException.class);

        assertThat(publisher.events()).hasSize(1);
        AuditEvent event = publisher.events().getFirst();
        assertThat(event.action()).isEqualTo("auth.refresh.replay");
        assertThat(event.attributes()).containsEntry("refreshTokenStatus", "not_found");
    }

    /**
     * 刷新时应通过 loadByUserId 重载最新用户角色/权限；轮换后重放旧 refresh_token 必须撤销家族并将活跃 access token 写入黑名单。
     */
    @Test
    void shouldReloadLatestUserAndBlacklistActiveAccessTokenWhenRotatedRefreshTokenReplayed() {
        bindAuthorizationServerContext();
        InMemoryOAuth2AuthorizationService authService = new InMemoryOAuth2AuthorizationService();
        InMemoryAuthorizationSessionRegistry sessionRegistry = new InMemoryAuthorizationSessionRegistry();
        InMemoryRefreshTokenTombstoneStore tombstoneStore = new InMemoryRefreshTokenTombstoneStore(100);
        CapturingAuditEventPublisher publisher = new CapturingAuditEventPublisher();
        Set<String> revokedTokenIds = new HashSet<>();
        JwtRevocationService revocationService = new JwtRevocationService() {
            @Override
            public void revoke(String tokenId, Duration ttl) {
                revokedTokenIds.add(tokenId);
            }

            @Override
            public boolean isRevoked(String tokenId) {
                return revokedTokenIds.contains(tokenId);
            }
        };

        AtomicReference<LoginUser> latestUserRef = new AtomicReference<>(
                new LoginUser("1001", "alice", "tenant-a", Set.of("manager"), Set.of("order:approve")));
        AtomicReference<RuntimeException> loadFailure = new AtomicReference<>();
        ChaosAuthorizationUserService userService = new ChaosAuthorizationUserService() {
            @Override
            public LoginUser authenticateByUsername(String username, String password) {
                throw new UnsupportedOperationException();
            }

            @Override
            public LoginUser loadByMobile(String mobile) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Optional<LoginUser> loadByUserId(String tenantId, String userId) {
                if (loadFailure.get() != null) {
                    throw loadFailure.get();
                }
                return Optional.ofNullable(latestUserRef.get());
            }
        };

        AtomicInteger seq = new AtomicInteger();
        AtomicReference<LoginUser> principalSeenByTokenGenerator = new AtomicReference<>();
        OAuth2TokenGenerator<OAuth2Token> tokenGenerator = (OAuth2TokenContext context) -> {
            if (context.getPrincipal() instanceof LoginUserAuthenticationToken loginAuth) {
                principalSeenByTokenGenerator.set(loginAuth.getPrincipal());
            }
            int idx = seq.incrementAndGet();
            if (OAuth2TokenType.REFRESH_TOKEN.equals(context.getTokenType())) {
                return new OAuth2RefreshToken("refresh-rotated-" + idx, Instant.now(), Instant.now().plusSeconds(3600));
            }
            return new OAuth2AccessToken(
                    OAuth2AccessToken.TokenType.BEARER,
                    "access-rotated-" + idx,
                    Instant.now(),
                    Instant.now().plusSeconds(600));
        };

        RegisteredClient client = rotatingClient();
        OAuth2ClientAuthenticationToken clientAuth = new OAuth2ClientAuthenticationToken(
                client, ClientAuthenticationMethod.CLIENT_SECRET_BASIC, "{noop}secret");

        LoginUser initialUser = new LoginUser("1001", "alice", "tenant-a", Set.of("user"), Set.of("order:read"));
        OAuth2Authorization initialAuth = OAuth2Authorization.withRegisteredClient(client)
                .id("auth-family-1")
                .principalName("1001")
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .authorizedScopes(Set.of("read"))
                .attribute(Principal.class.getName(), new LoginUserAuthenticationToken(initialUser))
                .attribute(ChaosJwtClaims.TENANT_ID, "tenant-a")
                .accessToken(new OAuth2AccessToken(
                        OAuth2AccessToken.TokenType.BEARER, "access-initial",
                        Instant.now(), Instant.now().plusSeconds(300)))
                .refreshToken(new OAuth2RefreshToken(
                        "refresh-initial", Instant.now(), Instant.now().plusSeconds(3600)))
                .build();
        authService.save(initialAuth);
        sessionRegistry.save(initialAuth);

        ChaosAuthorizationProperties properties = new ChaosAuthorizationProperties();
        properties.getRefreshToken().setSecurityEnabled(true);
        ChaosRefreshTokenAuthenticationProvider provider = new ChaosRefreshTokenAuthenticationProvider(
                authService,
                tokenGenerator,
                sessionRegistry,
                revocationService,
                userService,
                tombstoneStore,
                publisher,
                properties);

        // 1) 正常轮换刷新：令牌生成器看到最新的 manager 角色与 order:approve 权限
        OAuth2AccessTokenAuthenticationToken refreshed = (OAuth2AccessTokenAuthenticationToken) provider.authenticate(
                new OAuth2RefreshTokenAuthenticationToken("refresh-initial", clientAuth, Set.of("read"), Map.of()));
        assertThat(refreshed.getAccessToken().getTokenValue()).startsWith("access-rotated-");
        assertThat(principalSeenByTokenGenerator.get().roles()).containsExactly("manager");
        assertThat(principalSeenByTokenGenerator.get().permissions()).containsExactly("order:approve");
        // 被新 token 覆盖的旧 access token 必须进入黑名单，否则注销/踢人后旧 token 仍可用到过期
        assertThat(revocationService.isRevoked(
                com.chaos.security.api.token.JwtTokenIds.resolve(null, "access-initial"))).isTrue();

        // 2) 重放旧 refresh-initial：命中墓碑 -> 整个 auth-family-1 被移除，且最新活跃 access token 同步写入 JWT 黑名单！
        String activeAccessTokenValue = refreshed.getAccessToken().getTokenValue();
        assertThatThrownBy(() -> provider.authenticate(
                new OAuth2RefreshTokenAuthenticationToken("refresh-initial", clientAuth, Set.of("read"), Map.of())))
                .isInstanceOf(OAuth2AuthenticationException.class);
        assertThat(authService.findById("auth-family-1")).isNull();
        assertThat(revokedTokenIds).isNotEmpty();
        assertThat(revocationService.isRevoked(
                com.chaos.security.api.token.JwtTokenIds.resolve(null, activeAccessTokenValue))).isTrue();

        // 3) 账号被禁用时拒绝刷新
        OAuth2Authorization disabledAuth = OAuth2Authorization.withRegisteredClient(client)
                .id("auth-family-2")
                .principalName("1001")
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .authorizedScopes(Set.of("read"))
                .attribute(Principal.class.getName(), new LoginUserAuthenticationToken(initialUser))
                .attribute(ChaosJwtClaims.TENANT_ID, "tenant-a")
                .accessToken(new OAuth2AccessToken(
                        OAuth2AccessToken.TokenType.BEARER, "access-2",
                        Instant.now(), Instant.now().plusSeconds(300)))
                .refreshToken(new OAuth2RefreshToken(
                        "refresh-2", Instant.now(), Instant.now().plusSeconds(3600)))
                .build();
        authService.save(disabledAuth);
        loadFailure.set(new DisabledException("账号已禁用"));
        assertThatThrownBy(() -> provider.authenticate(
                new OAuth2RefreshTokenAuthenticationToken("refresh-2", clientAuth, Set.of("read"), Map.of())))
                .isInstanceOf(OAuth2AuthenticationException.class);

        // 4) 轮换模式下同一 refresh token 正被另一个请求使用（并发刷新）时拒绝，不签发第二套令牌
        loadFailure.set(null);
        assertThat(tombstoneStore.tryClaim(
                ChaosRefreshTokenAuthenticationProvider.hashToken("refresh-2"), Duration.ofMinutes(1))).isTrue();
        assertThatThrownBy(() -> provider.authenticate(
                new OAuth2RefreshTokenAuthenticationToken("refresh-2", clientAuth, Set.of("read"), Map.of())))
                .isInstanceOfSatisfying(OAuth2AuthenticationException.class, ex -> assertThat(ex.getError().getDescription())
                        .isEqualTo("refresh token is already being used"));
        assertThat(authService.findById("auth-family-2").getRefreshToken().getToken().getTokenValue())
                .isEqualTo("refresh-2");

        // 5) 占用存储（如 Redis）故障时按 OAuth2 server_error 返回，而不是原始异常
        RefreshTokenTombstoneStore failingStore = new InMemoryRefreshTokenTombstoneStore(16) {
            @Override
            public boolean tryClaim(String tokenHash, Duration ttl) {
                throw new IllegalStateException("redis down");
            }
        };
        ChaosRefreshTokenAuthenticationProvider failingProvider = new ChaosRefreshTokenAuthenticationProvider(
                authService, tokenGenerator, sessionRegistry, revocationService, userService, failingStore,
                publisher, properties);
        assertThatThrownBy(() -> failingProvider.authenticate(
                new OAuth2RefreshTokenAuthenticationToken("refresh-2", clientAuth, Set.of("read"), Map.of())))
                .isInstanceOfSatisfying(OAuth2AuthenticationException.class, ex -> assertThat(ex.getError().getErrorCode())
                        .isEqualTo(org.springframework.security.oauth2.core.OAuth2ErrorCodes.SERVER_ERROR));
    }

    private static void bindAuthorizationServerContext() {
        AuthorizationServerContextHolder.setContext(new AuthorizationServerContext() {
            @Override
            public String getIssuer() {
                return "https://auth.example.com";
            }

            @Override
            public AuthorizationServerSettings getAuthorizationServerSettings() {
                return AuthorizationServerSettings.builder().build();
            }
        });
    }

    private static RegisteredClient rotatingClient() {
        return RegisteredClient.withId("client-1")
                .clientId("client-1")
                .clientSecret("{noop}secret")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .scope("read")
                .tokenSettings(TokenSettings.builder().reuseRefreshTokens(false).build())
                .build();
    }

    private OAuth2TokenGenerator<?> unsupportedTokenGenerator() {
        return context -> {
            throw new UnsupportedOperationException("not used in replay test");
        };
    }

    private OAuth2ClientAuthenticationToken clientPrincipal() {
        RegisteredClient client = RegisteredClient.withId("client-1")
                .clientId("client-1")
                .clientSecret("{noop}secret")
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .build();
        return new OAuth2ClientAuthenticationToken(client, ClientAuthenticationMethod.CLIENT_SECRET_BASIC, null);
    }

    /**
     * 未覆盖 loadByUserId 的实现（含被代理的实现）应能识别出来，用于启动告警。
     */
    @Test
    void shouldDetectWhetherUserServiceReloadsUserOnRefresh() {
        assertThat(ChaosRefreshTokenAuthenticationProvider.reloadsUser(new SnapshotUserService())).isFalse();
        assertThat(ChaosRefreshTokenAuthenticationProvider.reloadsUser(new ReloadingUserService())).isTrue();
        assertThat(ChaosRefreshTokenAuthenticationProvider.reloadsUser(new SessionAwareUserService())).isTrue();
        assertThat(ChaosRefreshTokenAuthenticationProvider.reloadsUser(
                (ChaosAuthorizationUserService) new ProxyFactory(new ReloadingUserService()).getProxy())).isTrue();
        assertThat(ChaosRefreshTokenAuthenticationProvider.reloadsUser(
                (ChaosAuthorizationUserService) new ProxyFactory(new SnapshotUserService()).getProxy())).isFalse();
    }

    private static class SnapshotUserService implements ChaosAuthorizationUserService {

        @Override
        public LoginUser authenticateByUsername(String username, String password) {
            return null;
        }

        @Override
        public LoginUser loadByMobile(String mobile) {
            return null;
        }
    }

    private static final class ReloadingUserService extends SnapshotUserService {

        @Override
        public Optional<LoginUser> loadByUserId(String tenantId, String userId) {
            return Optional.empty();
        }
    }

    /**
     * 只覆盖带授权对象的重载也算会重新加载用户。
     */
    private static final class SessionAwareUserService extends SnapshotUserService {

        @Override
        public Optional<LoginUser> loadByUserId(String tenantId, String userId, OAuth2Authorization authorization) {
            return Optional.empty();
        }
    }

    /**
     * 未覆盖带授权对象的重载时，它委托两个参数的版本，已有实现不用改。
     */
    @Test
    void shouldDelegateSessionAwareReloadToLegacyOverloadByDefault() {
        LoginUser reloaded = new LoginUser("1001", "alice", "tenant-a", Set.of("user"), Set.of());
        ChaosAuthorizationUserService userService = new SnapshotUserService() {
            @Override
            public Optional<LoginUser> loadByUserId(String tenantId, String userId) {
                return Optional.of(reloaded);
            }
        };

        assertThat(userService.loadByUserId("tenant-a", "1001", null)).contains(reloaded);
    }
}
