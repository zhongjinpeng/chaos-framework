package com.chaos.authorization.oidc;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.authorization.kickout.InMemoryAuthorizationSessionRegistry;
import com.chaos.authorization.session.AuthorizationSessionAttributes;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

class OidcBackChannelLogoutServiceTest {

    private final InMemoryOAuth2AuthorizationService authorizationService = new InMemoryOAuth2AuthorizationService();

    private final InMemoryAuthorizationSessionRegistry sessionRegistry = new InMemoryAuthorizationSessionRegistry();

    private RSAPublicKey publicKey;

    private NimbusJwtEncoder encoder;

    @BeforeEach
    void createSigningKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keyPair = generator.generateKeyPair();
        publicKey = (RSAPublicKey) keyPair.getPublic();
        RSAKey jwk = new RSAKey.Builder(publicKey)
                .privateKey((RSAPrivateKey) keyPair.getPrivate())
                .keyID("test-key")
                .build();
        encoder = new NimbusJwtEncoder(new ImmutableJWKSet<SecurityContext>(new JWKSet(jwk)));
    }

    @Test
    void shouldIssueLogoutTokenRequiredBySpecification() throws Exception {
        OidcBackChannelLogoutService service = service(OidcTestFixtures.client("app", null, "openid"));

        String token = service.logoutToken("app", "1001", "sid-1", "https://auth.example.com");

        // 通用的 JWT 解码器只接受 typ=JWT，这里直接验签并读取头与 claims
        SignedJWT jwt = SignedJWT.parse(token);
        assertThat(jwt.verify(new RSASSAVerifier(publicKey))).isTrue();
        JWTClaimsSet claims = jwt.getJWTClaimsSet();
        assertThat(jwt.getHeader().getType().getType()).isEqualTo(OidcBackChannelLogoutService.LOGOUT_TOKEN_TYPE);
        assertThat(claims.getIssuer()).isEqualTo("https://auth.example.com");
        assertThat(claims.getSubject()).isEqualTo("1001");
        assertThat(claims.getAudience()).containsExactly("app");
        assertThat(claims.getStringClaim("sid")).isEqualTo("sid-1");
        assertThat(claims.getJWTID()).isNotBlank();
        assertThat(claims.getExpirationTime()).isAfter(claims.getIssueTime());
        assertThat(claims.getJSONObjectClaim("events")).containsKey(OidcBackChannelLogoutService.LOGOUT_EVENT);
        // 规范禁止 logout_token 带 nonce
        assertThat(claims.getClaims()).doesNotContainKey("nonce");
    }

    @Test
    void shouldOnlyAcceptHttpsOrLoopbackNotificationAddress() {
        assertThat(uri("https://app.example.com/backchannel")).isNotNull();
        assertThat(uri("http://127.0.0.1:8080/backchannel")).isNotNull();
        assertThat(uri("http://localhost:8080/backchannel")).isNotNull();
        assertThat(uri("http://app.example.com/backchannel")).isNull();
        assertThat(uri("https://user:pass@app.example.com/backchannel")).isNull();
        assertThat(uri("https://app.example.com/backchannel#fragment")).isNull();
        assertThat(uri("ftp://app.example.com/backchannel")).isNull();
        assertThat(uri("not a uri")).isNull();
        assertThat(uri(null)).isNull();
    }

    /**
     * 只通知在该会话下登录过、且登记了通知地址的应用；同一应用只通知一次。
     */
    @Test
    void shouldNotifyClientsOfMatchingSessionOnce() {
        RegisteredClient notified = OidcTestFixtures.client("app-a", "http://127.0.0.1:9/backchannel", "openid");
        RegisteredClient silent = OidcTestFixtures.client("app-b", null, "openid");
        OidcBackChannelLogoutService service = service(notified, silent);
        Instant expiresAt = Instant.now().plusSeconds(300);
        register(bound(OidcTestFixtures.authorization(notified, "a-1", "access-1", expiresAt, true), "sid-1"));
        register(bound(OidcTestFixtures.authorization(notified, "a-2", "access-2", expiresAt, true), "sid-1"));
        register(bound(OidcTestFixtures.authorization(notified, "a-3", "access-3", expiresAt, true), "sid-other"));
        register(bound(OidcTestFixtures.authorization(silent, "a-4", "access-4", expiresAt, true), "sid-1"));
        // 没有 id_token 的授权（例如密码登录）不属于 OIDC 会话
        register(OidcTestFixtures.authorization(notified, "a-5", "access-5", expiresAt, false));

        assertThat(service.logoutSession("tenant-a", "1001", "sid-1")).isEqualTo(1);
        assertThat(service.logoutSession("tenant-a", "1001", "sid-missing")).isZero();
        assertThat(service.logoutSession("tenant-a", "", "sid-1")).isZero();
        // 不指定会话标识时按会话分别通知
        assertThat(service.logoutSession("tenant-a", "1001", null)).isEqualTo(2);
    }

    private static java.net.URI uri(String configured) {
        return OidcBackChannelLogoutService.notificationUri(OidcTestFixtures.client("app", configured, "openid"));
    }

    private static OAuth2Authorization bound(OAuth2Authorization authorization, String sessionId) {
        return OAuth2Authorization.from(authorization)
                .attributes(attributes -> attributes.putAll(
                        Map.of(AuthorizationSessionAttributes.SSO_SESSION_ID, sessionId)))
                .build();
    }

    private void register(OAuth2Authorization authorization) {
        authorizationService.save(authorization);
        sessionRegistry.save(authorization);
    }

    private OidcBackChannelLogoutService service(RegisteredClient... clients) {
        return new OidcBackChannelLogoutService(
                authorizationService, sessionRegistry, new InMemoryRegisteredClientRepository(clients), encoder,
                "https://auth.example.com", Duration.ofMillis(200), Duration.ofMinutes(2));
    }
}
