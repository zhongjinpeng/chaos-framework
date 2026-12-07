package com.chaos.security.redis.authorization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKMatcher;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/**
 * {@link RedisJwkSource} 共享签名密钥与动态轮换单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class RedisJwkSourceTest {

    @Test
    @SuppressWarnings("unchecked")
    void shouldConvergeAcrossReplicasAndPreservePreviousPublicKeyOnRotation() throws Exception {
        Map<String, String> backing = new HashMap<>();
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.get("chaos:test:jwks")).thenAnswer(inv -> backing.get("chaos:test:jwks"));
        when(valueOps.setIfAbsent(org.mockito.ArgumentMatchers.eq("chaos:test:jwks"), org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(inv -> {
                    String val = inv.getArgument(1);
                    return backing.putIfAbsent("chaos:test:jwks", val) == null;
                });
        org.mockito.Mockito.doAnswer(inv -> {
            backing.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(valueOps).set(org.mockito.ArgumentMatchers.eq("chaos:test:jwks"), org.mockito.ArgumentMatchers.anyString());

        RSAKey key1 = generateRsa("kid-1");
        RSAKey key2 = generateRsa("kid-2");
        Clock fixedClock = Clock.fixed(Instant.parse("2026-06-01T00:00:00Z"), ZoneOffset.UTC);

        RedisJwkSource replica1 = new RedisJwkSource(
                redisTemplate, "chaos:test:jwks", () -> new JWKSet(key1), List.of(), Duration.ofMinutes(5), fixedClock);
        RedisJwkSource replica2 = new RedisJwkSource(
                redisTemplate, "chaos:test:jwks", () -> new JWKSet(key2), List.of(), Duration.ofMinutes(5), fixedClock);

        List<JWK> r1Keys = replica1.get(new JWKSelector(new JWKMatcher.Builder().build()), null);
        List<JWK> r2Keys = replica2.get(new JWKSelector(new JWKMatcher.Builder().build()), null);
        // 两个副本收敛到同一把初始密钥 kid-1（包含签名私钥）
        assertThat(r1Keys).singleElement().satisfies(jwk -> {
            assertThat(jwk.getKeyID()).isEqualTo("kid-1");
            assertThat(jwk.isPrivate()).isTrue();
        });
        assertThat(r2Keys).singleElement().satisfies(jwk -> assertThat(jwk.getKeyID()).isEqualTo("kid-1"));

        // 在线轮换至 kid-3：kid-3 为新私钥，旧密钥 kid-1 保留为仅含公钥的验签密钥
        RSAKey key3 = generateRsa("kid-3");
        replica1.rotate(key3);
        replica2.invalidateCache();

        List<JWK> rotatedKeys = replica2.get(new JWKSelector(new JWKMatcher.Builder().build()), null);
        assertThat(rotatedKeys).hasSize(2);
        assertThat(rotatedKeys.get(0).getKeyID()).isEqualTo("kid-3");
        assertThat(rotatedKeys.get(0).isPrivate()).isTrue();
        assertThat(rotatedKeys.get(1).getKeyID()).isEqualTo("kid-1");
        assertThat(rotatedKeys.get(1).isPrivate()).isFalse();

        assertThatThrownBy(() -> replica1.rotate(key3.toPublicJWK()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldMergeAdditionalPublicKeysAndHandleUncachedOrCorruptedPayloads() throws Exception {
        Map<String, String> backing = new HashMap<>();
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.get("chaos:authorization:jwk:set"))
                .thenAnswer(inv -> backing.get("chaos:authorization:jwk:set"));
        when(valueOps.setIfAbsent(
                org.mockito.ArgumentMatchers.eq("chaos:authorization:jwk:set"),
                org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(inv -> {
                    backing.putIfAbsent("chaos:authorization:jwk:set", inv.getArgument(1));
                    return false; // 模拟并发竞争落败后二次回读
                });

        RSAKey primary = generateRsa("kid-main");
        RSAKey extra = generateRsa("kid-extra");
        RedisJwkSource source = new RedisJwkSource(
                redisTemplate,
                " ",
                () -> new JWKSet(primary),
                List.of(primary.toPublicJWK(), extra.toPublicJWK()),
                Duration.ZERO
        );

        List<JWK> keys = source.get(new JWKSelector(new JWKMatcher.Builder().build()), null);
        assertThat(keys).extracting(JWK::getKeyID).containsExactly("kid-main", "kid-extra");

        backing.put("chaos:authorization:jwk:set", "not-valid-json");
        assertThatThrownBy(() -> source.get(new JWKSelector(new JWKMatcher.Builder().build()), null))
                .isInstanceOf(com.nimbusds.jose.KeySourceException.class);
        assertThatThrownBy(() -> source.rotate(generateRsa("kid-new")))
                .isInstanceOf(IllegalStateException.class);
    }

    private static RSAKey generateRsa(String kid) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        return new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                .privateKey((RSAPrivateKey) pair.getPrivate())
                .keyID(kid)
                .build();
    }
}
