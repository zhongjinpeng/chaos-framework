package com.chaos.security.redis.authorization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;
import org.junit.jupiter.api.Test;

/**
 * {@link AesGcmJwkSetProtector} 单元测试。
 */
class AesGcmJwkSetProtectorTest {

    private static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);

    /**
     * 加密结果带版本前缀、每次 IV 不同，且能解回原文。
     */
    @Test
    void shouldRoundTripWithRandomIv() {
        AesGcmJwkSetProtector protector = new AesGcmJwkSetProtector(KEY);

        String first = protector.protect("{\"keys\":[]}");
        String second = protector.protect("{\"keys\":[]}");

        assertThat(first).startsWith(AesGcmJwkSetProtector.PREFIX).isNotEqualTo(second);
        assertThat(protector.isProtected(first)).isTrue();
        assertThat(protector.unprotect(first)).isEqualTo("{\"keys\":[]}");
    }

    /**
     * 不带前缀的历史明文原样返回，并标记为需要重新加密。
     */
    @Test
    void shouldPassThroughLegacyPlaintext() {
        AesGcmJwkSetProtector protector = new AesGcmJwkSetProtector(KEY);

        assertThat(protector.unprotect("{\"keys\":[]}")).isEqualTo("{\"keys\":[]}");
        assertThat(protector.isProtected("{\"keys\":[]}")).isFalse();
    }

    /**
     * 密文被篡改时解密失败。
     */
    @Test
    void shouldRejectTamperedCiphertext() {
        AesGcmJwkSetProtector protector = new AesGcmJwkSetProtector(KEY);
        String encrypted = protector.protect("{\"keys\":[]}");
        byte[] payload = Base64.getDecoder().decode(encrypted.substring(AesGcmJwkSetProtector.PREFIX.length()));
        payload[payload.length - 1] ^= 1;
        String tampered = AesGcmJwkSetProtector.PREFIX + Base64.getEncoder().encodeToString(payload);

        assertThatThrownBy(() -> protector.unprotect(tampered)).isInstanceOf(IllegalStateException.class);
    }

    /**
     * 过短的口令在构造期拒绝；足够长的口令经 SHA-256 派生密钥。
     */
    @Test
    void shouldValidateSecret() {
        assertThatThrownBy(() -> new AesGcmJwkSetProtector(" ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AesGcmJwkSetProtector("short-secret")).isInstanceOf(IllegalArgumentException.class);
        AesGcmJwkSetProtector passphrase = new AesGcmJwkSetProtector("a-long-random-passphrase-of-32-chars!");
        assertThat(passphrase.unprotect(passphrase.protect("x"))).isEqualTo("x");
    }
}
