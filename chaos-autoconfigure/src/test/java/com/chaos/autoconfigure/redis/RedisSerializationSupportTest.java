package com.chaos.autoconfigure.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.ObjectOutputStream;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.SerializationException;
import org.springframework.util.LinkedMultiValueMap;

/**
 * {@link RedisSerializationSupport#authorizationJdkSerializer()} 白名单反序列化单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class RedisSerializationSupportTest {

    private final RedisSerializer<Object> serializer = RedisSerializationSupport.authorizationJdkSerializer();

    @Test
    void shouldRoundTripAllowlistedTypes() {
        Instant now = Instant.parse("2026-12-05T00:00:00Z");

        assertThat(serializer.deserialize(serializer.serialize("safe-string"))).isEqualTo("safe-string");
        assertThat(serializer.deserialize(serializer.serialize(now))).isEqualTo(now);
    }

    @Test
    void shouldRejectClassOutsideAllowlist() throws Exception {
        LinkedMultiValueMap<String, String> notAllowlisted = new LinkedMultiValueMap<>();
        notAllowlisted.add("key", "value");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream output = new ObjectOutputStream(bytes)) {
            output.writeObject(notAllowlisted);
        }

        assertThatThrownBy(() -> serializer.deserialize(bytes.toByteArray()))
                .isInstanceOf(SerializationException.class)
                .hasMessageContaining("Blocked unauthorized class");
    }

    @Test
    void shouldTreatEmptyBytesAsNull() {
        assertThat(serializer.serialize(null)).isEmpty();
        assertThat(serializer.deserialize(new byte[0])).isNull();
    }

    /**
     * 收窄 JDK 白名单后，授权服务器实际存储的对象图（授权、令牌、OIDC claim、认证主体、客户端）仍能完整往返。
     */
    @Test
    void shouldRoundTripAuthorizationServerObjectGraph() throws Exception {
        Instant issuedAt = Instant.parse("2026-12-05T00:00:00Z");
        org.springframework.security.oauth2.server.authorization.client.RegisteredClient client =
                org.springframework.security.oauth2.server.authorization.client.RegisteredClient.withId("c-1")
                        .clientId("web")
                        .clientSecret("{noop}secret")
                        .clientAuthenticationMethod(org.springframework.security.oauth2.core
                                .ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                        .authorizationGrantType(org.springframework.security.oauth2.core
                                .AuthorizationGrantType.AUTHORIZATION_CODE)
                        .authorizationGrantType(org.springframework.security.oauth2.core
                                .AuthorizationGrantType.REFRESH_TOKEN)
                        .redirectUri("https://app.example.com/callback")
                        .scope("openid")
                        .build();
        java.util.Map<String, Object> claims = new java.util.concurrent.ConcurrentHashMap<>();
        claims.put("iss", new java.net.URL("https://auth.example.com"));
        claims.put("sub", "1001");
        claims.put("amount", new java.math.BigDecimal("1.5"));
        claims.put("aud", java.util.List.of("web"));
        org.springframework.security.authentication.UsernamePasswordAuthenticationToken principal =
                org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(
                        "alice", null, java.util.List.of(
                                new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_user")));
        org.springframework.security.oauth2.server.authorization.OAuth2Authorization authorization =
                org.springframework.security.oauth2.server.authorization.OAuth2Authorization
                        .withRegisteredClient(client)
                        .principalName("alice")
                        .authorizationGrantType(org.springframework.security.oauth2.core
                                .AuthorizationGrantType.AUTHORIZATION_CODE)
                        .authorizedScopes(java.util.Set.of("openid"))
                        .attribute(java.security.Principal.class.getName(), principal)
                        .token(new org.springframework.security.oauth2.core.OAuth2AccessToken(
                                        org.springframework.security.oauth2.core.OAuth2AccessToken.TokenType.BEARER,
                                        "access", issuedAt, issuedAt.plusSeconds(600), java.util.Set.of("openid")),
                                metadata -> metadata.put(org.springframework.security.oauth2.server.authorization
                                        .OAuth2Authorization.Token.CLAIMS_METADATA_NAME, claims))
                        .refreshToken(new org.springframework.security.oauth2.core.OAuth2RefreshToken(
                                "refresh", issuedAt, issuedAt.plusSeconds(3600)))
                        .token(new org.springframework.security.oauth2.core.oidc.OidcIdToken(
                                "id-token", issuedAt, issuedAt.plusSeconds(600), claims))
                        .build();

        Object restoredAuthorization = serializer.deserialize(serializer.serialize(authorization));
        Object restoredClient = serializer.deserialize(serializer.serialize(client));

        assertThat(restoredAuthorization).isEqualTo(authorization);
        assertThat(restoredClient).isEqualTo(client);
    }

    /**
     * 可序列化但与授权对象无关的 JDK 类（反序列化利用链常用的包）被拒绝，不再因为以 java. 开头就放行。
     */
    @Test
    void shouldRejectJdkClassesOutsideTheNarrowedAllowlist() throws Exception {
        for (Object payload : java.util.List.of(
                new java.awt.Point(1, 2),
                new java.beans.PropertyChangeSupport("source"),
                new java.io.File("/tmp/x"))) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ObjectOutputStream output = new ObjectOutputStream(bytes)) {
                output.writeObject(payload);
            }

            assertThatThrownBy(() -> serializer.deserialize(bytes.toByteArray()))
                    .as(payload.getClass().getName())
                    .isInstanceOf(SerializationException.class);
        }
    }
}
