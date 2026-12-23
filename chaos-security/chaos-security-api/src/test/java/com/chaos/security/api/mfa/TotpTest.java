package com.chaos.security.api.mfa;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * {@link Totp} 测试。
 *
 * @author Michael
 * @since 4.4.0
 */
class TotpTest {

    /** RFC 6238 附录 B 的 SHA1 测试向量，取后 6 位。 */
    @ParameterizedTest
    @CsvSource({"59,287082", "1111111109,081804", "1111111111,050471", "1234567890,005924", "2000000000,279037",
            "20000000000,353130"})
    void shouldMatchRfcVectors(long seconds, String expected) {
        String secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";
        Instant now = Instant.ofEpochSecond(seconds);

        assertThat(Totp.generate(secret, now)).isEqualTo(expected);
        assertThat(Totp.match(secret, expected, now)).hasValue(seconds / 30);
    }

    @Test
    void shouldTolerateOneStepOnly() {
        String secret = Totp.generateSecret();
        Instant now = Instant.parse("2026-12-01T00:00:00Z");
        String code = Totp.generate(secret, now);

        assertThat(Totp.match(secret, code, now.plusSeconds(30))).isPresent();
        assertThat(Totp.match(secret, code, now.plusSeconds(90))).isEmpty();
        assertThat(Totp.match(secret, "12345", now)).isEmpty();
        assertThat(Totp.provisioningUri("天眼", "a b", secret)).startsWith("otpauth://totp/%E5%A4%A9%E7%9C%BC:a%20b?");
    }
}
