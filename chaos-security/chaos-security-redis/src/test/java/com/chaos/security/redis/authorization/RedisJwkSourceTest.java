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
        Instant start = Instant.parse("2026-06-01T00:00:00Z");
        java.util.concurrent.atomic.AtomicReference<Instant> now = new java.util.concurrent.atomic.AtomicReference<>(start);
        Clock fixedClock = new Clock() {
            @Override
            public java.time.ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };

        RedisJwkSource replica1 = new RedisJwkSource(
                redisTemplate, "chaos:test:jwks", () -> new JWKSet(key1), List.of(), Duration.ofMinutes(5), fixedClock);
        RedisJwkSource replica2 = new RedisJwkSource(
                redisTemplate, "chaos:test:jwks", () -> new JWKSet(key2), List.of(), Duration.ofMinutes(5), fixedClock);
        // 默认启用延迟 = cacheTtl + 30s
        assertThat(replica1.getRotationActivationDelay()).isEqualTo(Duration.ofMinutes(5).plusSeconds(30));

        List<JWK> r1Keys = replica1.get(new JWKSelector(new JWKMatcher.Builder().build()), null);
        List<JWK> r2Keys = replica2.get(new JWKSelector(new JWKMatcher.Builder().build()), null);
        // 两个副本收敛到同一把初始密钥 kid-1（包含签名私钥）
        assertThat(r1Keys).singleElement().satisfies(jwk -> {
            assertThat(jwk.getKeyID()).isEqualTo("kid-1");
            assertThat(jwk.isPrivate()).isTrue();
        });
        assertThat(r2Keys).singleElement().satisfies(jwk -> assertThat(jwk.getKeyID()).isEqualTo("kid-1"));

        // 两阶段轮换至 kid-3：kid-3 立即发布，启用延迟内仍由 kid-1 签发
        RSAKey key3 = generateRsa("kid-3");
        replica1.rotate(key3, Duration.ofSeconds(90));
        replica2.invalidateCache();
        JWKSelector all = new JWKSelector(new JWKMatcher.Builder().build());

        List<JWK> rotatedKeys = replica2.get(all, null);
        assertThat(rotatedKeys).extracting(JWK::getKeyID).containsExactly("kid-3", "kid-1");
        assertThat(rotatedKeys.get(0).isPrivate()).isTrue();
        assertThat(rotatedKeys.get(1).isPrivate()).isTrue();
        assertThat(replica2.getSigningKeys(all, null)).extracting(JWK::getKeyID).containsExactly("kid-1");
        assertThat(replica1.getSigningKeys(all, null)).extracting(JWK::getKeyID).containsExactly("kid-1");

        // 启用时间到达后各副本按本地时钟切换签名密钥，无需等缓存刷新
        now.set(start.plusSeconds(91));
        assertThat(replica2.getSigningKeys(all, null)).extracting(JWK::getKeyID).containsExactly("kid-3");

        // 再次轮换：kid-3（当前签名密钥）保留私钥，更早的 kid-1 退化为公钥
        replica1.rotate(generateRsa("kid-4"), Duration.ZERO);
        replica2.invalidateCache();
        List<JWK> secondRotation = replica2.get(all, null);
        assertThat(secondRotation).extracting(JWK::getKeyID).containsExactly("kid-4", "kid-3", "kid-1");
        assertThat(secondRotation.get(2).isPrivate()).isFalse();
        assertThat(replica2.getSigningKeys(all, null)).extracting(JWK::getKeyID).containsExactly("kid-4");

        assertThatThrownBy(() -> replica1.rotate(key3.toPublicJWK()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldDemoteSupersededPrivateKeyOnceNewKeyIsActive() throws Exception {
        Map<String, String> backing = new HashMap<>();
        StringRedisTemplate redisTemplate = backedTemplate(backing, "chaos:test:jwks");
        Instant start = Instant.parse("2026-06-01T00:00:00Z");
        java.util.concurrent.atomic.AtomicReference<Instant> now = new java.util.concurrent.atomic.AtomicReference<>(start);
        Clock clock = new Clock() {
            @Override
            public java.time.ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
        RedisJwkSource source = new RedisJwkSource(redisTemplate, "chaos:test:jwks",
                () -> new JWKSet(generateRsaUnchecked("kid-1")), List.of(), Duration.ofMinutes(1), clock);
        JWKSelector all = new JWKSelector(new JWKMatcher.Builder().build());
        source.get(all, null);

        source.rotate(generateRsa("kid-2"), Duration.ofSeconds(90));
        source.invalidateCache();
        // 启用前：两把私钥都保留，仍由 kid-1 签发
        assertThat(source.get(all, null)).allMatch(JWK::isPrivate);
        assertThat(source.getSigningKeys(all, null)).extracting(JWK::getKeyID).containsExactly("kid-1");

        now.set(start.plusSeconds(91));
        source.invalidateCache();
        List<JWK> afterActivation = source.get(all, null);
        assertThat(afterActivation).extracting(JWK::getKeyID).containsExactly("kid-2", "kid-1");
        assertThat(afterActivation.get(0).isPrivate()).isTrue();
        assertThat(afterActivation.get(1).isPrivate()).isFalse();
        assertThat(source.getSigningKeys(all, null)).extracting(JWK::getKeyID).containsExactly("kid-2");
        // Redis 中的旧私钥同样被移除
        JWKSet stored = JWKSet.parse(backing.get("chaos:test:jwks"));
        assertThat(stored.getKeyByKeyId("kid-1").isPrivate()).isFalse();
        assertThat(stored.getKeyByKeyId("kid-2").isPrivate()).isTrue();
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

    /**
     * 配置加密后 Redis 中只保存密文，私钥不能以明文出现；多副本用同一密钥仍能收敛与轮换。
     */
    @Test
    void shouldStoreEncryptedJwkSetWhenProtectorConfigured() throws Exception {
        Map<String, String> backing = new HashMap<>();
        StringRedisTemplate redisTemplate = backedTemplate(backing, "chaos:test:jwks");
        AesGcmJwkSetProtector protector = new AesGcmJwkSetProtector(SECRET);
        RSAKey key1 = generateRsa("kid-1");

        RedisJwkSource replica1 = encryptedSource(redisTemplate, () -> new JWKSet(key1), protector);
        RedisJwkSource replica2 = encryptedSource(
                redisTemplate, () -> new JWKSet(generateRsaUnchecked("kid-2")), new AesGcmJwkSetProtector(SECRET));

        assertThat(replica1.get(ALL, null)).singleElement().satisfies(jwk -> assertThat(jwk.isPrivate()).isTrue());
        String stored = backing.get("chaos:test:jwks");
        assertThat(stored).startsWith(AesGcmJwkSetProtector.PREFIX).doesNotContain("kid-1").doesNotContain("\"d\"");
        assertThat(replica2.get(ALL, null)).singleElement()
                .satisfies(jwk -> assertThat(jwk.getKeyID()).isEqualTo("kid-1"));

        replica1.rotate(generateRsa("kid-3"));
        assertThat(backing.get("chaos:test:jwks")).startsWith(AesGcmJwkSetProtector.PREFIX).doesNotContain("kid-3");
        replica2.invalidateCache();
        assertThat(replica2.get(ALL, null)).extracting(JWK::getKeyID).containsExactly("kid-3", "kid-1");
    }

    /**
     * 滚动升级：新实例配置了密钥但未开启迁移时，历史明文保持明文（含密钥轮换），未配置密钥的旧实例仍能读取。
     */
    @Test
    void shouldKeepLegacyPlaintextFormatWhenMigrationDisabled() throws Exception {
        Map<String, String> backing = new HashMap<>();
        StringRedisTemplate redisTemplate = backedTemplate(backing, "chaos:test:jwks");
        RSAKey legacy = generateRsa("kid-legacy");
        String legacyJson = new JWKSet(legacy).toString(false);
        backing.put("chaos:test:jwks", legacyJson);

        RedisJwkSource upgraded = encryptedSource(
                redisTemplate, () -> new JWKSet(generateRsaUnchecked("kid-other")), new AesGcmJwkSetProtector(SECRET));
        RedisJwkSource oldInstance = new RedisJwkSource(redisTemplate, "chaos:test:jwks",
                () -> new JWKSet(generateRsaUnchecked("kid-old")), List.of(), Duration.ZERO);

        assertThat(upgraded.isMigratePlaintext()).isFalse();
        assertThat(upgraded.get(ALL, null)).singleElement()
                .satisfies(jwk -> assertThat(jwk.getKeyID()).isEqualTo("kid-legacy"));
        assertThat(backing.get("chaos:test:jwks")).isEqualTo(legacyJson);

        upgraded.rotate(generateRsa("kid-rotated"));
        assertThat(backing.get("chaos:test:jwks")).doesNotStartWith(AesGcmJwkSetProtector.PREFIX)
                .contains("kid-rotated");
        assertThat(oldInstance.get(ALL, null)).extracting(JWK::getKeyID).containsExactly("kid-rotated", "kid-legacy");
    }

    /**
     * 显式开启迁移后，历史明文在加载时以 CAS 迁移为密文。
     */
    @Test
    void shouldReadLegacyPlaintextAndMigrateToEncryptedWhenEnabled() throws Exception {
        Map<String, String> backing = new HashMap<>();
        StringRedisTemplate redisTemplate = backedTemplate(backing, "chaos:test:jwks");
        RSAKey legacy = generateRsa("kid-legacy");
        backing.put("chaos:test:jwks", new JWKSet(legacy).toString(false));

        RedisJwkSource source = encryptedSource(
                redisTemplate, () -> new JWKSet(generateRsaUnchecked("kid-other")), new AesGcmJwkSetProtector(SECRET));
        source.setMigratePlaintext(true);

        assertThat(source.get(ALL, null)).singleElement().satisfies(jwk -> {
            assertThat(jwk.getKeyID()).isEqualTo("kid-legacy");
            assertThat(jwk.isPrivate()).isTrue();
        });
        assertThat(backing.get("chaos:test:jwks")).startsWith(AesGcmJwkSetProtector.PREFIX);
        assertThat(new AesGcmJwkSetProtector(SECRET).unprotect(backing.get("chaos:test:jwks"))).contains("kid-legacy");
    }

    /**
     * 显式开启迁移后，即使轮换前尚未加载过，轮换写入也会改为密文。
     */
    @Test
    void shouldEncryptOnRotationWhenMigrationEnabled() throws Exception {
        Map<String, String> backing = new HashMap<>();
        StringRedisTemplate redisTemplate = backedTemplate(backing, "chaos:test:jwks");
        backing.put("chaos:test:jwks", new JWKSet(generateRsa("kid-legacy")).toString(false));
        RedisJwkSource source = encryptedSource(
                redisTemplate, () -> new JWKSet(generateRsaUnchecked("kid-other")), new AesGcmJwkSetProtector(SECRET));
        source.setMigratePlaintext(true);

        source.rotate(generateRsa("kid-new"));

        assertThat(backing.get("chaos:test:jwks")).startsWith(AesGcmJwkSetProtector.PREFIX);
        assertThat(source.get(ALL, null)).extracting(JWK::getKeyID).containsExactly("kid-new", "kid-legacy");
    }

    /**
     * 密钥不一致或未配置密钥时读取加密值必须失败，而不是悄悄生成新密钥。
     */
    @Test
    void shouldFailWhenEncryptedValueCannotBeDecrypted() throws Exception {
        Map<String, String> backing = new HashMap<>();
        StringRedisTemplate redisTemplate = backedTemplate(backing, "chaos:test:jwks");
        backing.put("chaos:test:jwks", new AesGcmJwkSetProtector(SECRET).protect(
                new JWKSet(generateRsa("kid-1")).toString(false)));

        RedisJwkSource wrongKey = encryptedSource(redisTemplate, () -> new JWKSet(generateRsaUnchecked("kid-x")),
                new AesGcmJwkSetProtector("another-passphrase-with-at-least-32-chars"));
        RedisJwkSource noKey = new RedisJwkSource(redisTemplate, "chaos:test:jwks",
                () -> new JWKSet(generateRsaUnchecked("kid-y")), List.of(), Duration.ZERO);

        assertThatThrownBy(() -> wrongKey.get(ALL, null))
                .isInstanceOf(com.nimbusds.jose.KeySourceException.class)
                .hasMessageContaining("redis-encryption-key");
        assertThatThrownBy(() -> noKey.get(ALL, null))
                .isInstanceOf(com.nimbusds.jose.KeySourceException.class)
                .hasMessageContaining("redis-encryption-key");
    }

    private static final String SECRET = java.util.Base64.getEncoder().encodeToString(new byte[32]);

    private static final JWKSelector ALL = new JWKSelector(new JWKMatcher.Builder().build());

    private static RedisJwkSource encryptedSource(
            StringRedisTemplate redisTemplate,
            java.util.function.Supplier<JWKSet> initial,
            JwkSetProtector protector) {
        return new RedisJwkSource(redisTemplate, "chaos:test:jwks", initial, List.of(), Duration.ZERO,
                Clock.systemUTC(), 8, protector);
    }

    @SuppressWarnings("unchecked")
    private static StringRedisTemplate backedTemplate(Map<String, String> backing, String key) {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(key)).thenAnswer(inv -> backing.get(key));
        when(valueOps.setIfAbsent(org.mockito.ArgumentMatchers.eq(key), org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(inv -> backing.putIfAbsent(key, inv.getArgument(1)) == null);
        org.mockito.Mockito.doAnswer(inv -> {
            backing.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(valueOps).set(org.mockito.ArgumentMatchers.eq(key), org.mockito.ArgumentMatchers.anyString());
        when(redisTemplate.execute(
                org.mockito.ArgumentMatchers.<org.springframework.data.redis.core.script.RedisScript<Long>>any(),
                org.mockito.ArgumentMatchers.<List<String>>any(),
                org.mockito.ArgumentMatchers.<Object>any(),
                org.mockito.ArgumentMatchers.<Object>any()))
                .thenAnswer(inv -> {
                    String expected = inv.getArgument(2);
                    String updated = inv.getArgument(3);
                    if (expected.equals(backing.get(key))) {
                        backing.put(key, updated);
                        return 1L;
                    }
                    return 0L;
                });
        return redisTemplate;
    }

    private static RSAKey generateRsaUnchecked(String kid) {
        try {
            return generateRsa(kid);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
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
