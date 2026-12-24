package com.chaos.authorization.grant;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TrustedUserIpsTest {

    private static final Set<String> TRUSTED = Set.of("bff");

    @Test
    void shouldUseUserIpFromTrustedClient() {
        Map<String, Object> parameters = Map.of("ip", "10.0.0.5", "user_ip", " 203.0.113.9 ");

        assertThat(TrustedUserIps.apply(parameters, "bff", TRUSTED)).containsEntry("ip", "203.0.113.9");
    }

    @Test
    void shouldIgnoreUserIpFromOtherClients() {
        Map<String, Object> parameters = Map.of("ip", "10.0.0.5", "user_ip", "203.0.113.9");

        assertThat(TrustedUserIps.apply(parameters, "spa", TRUSTED)).isSameAs(parameters);
        assertThat(TrustedUserIps.apply(parameters, "bff", Set.of())).isSameAs(parameters);
    }

    @Test
    void shouldIgnoreMalformedUserIp() {
        assertThat(TrustedUserIps.resolve(Map.of("user_ip", "evil.example.com"), "bff", TRUSTED)).isNull();
        assertThat(TrustedUserIps.resolve(Map.of("user_ip", "1.1.1.1\r\nX-Injected: 1"), "bff", TRUSTED)).isNull();
        assertThat(TrustedUserIps.resolve(Map.of("user_ip", "f".repeat(46)), "bff", TRUSTED)).isNull();
        assertThat(TrustedUserIps.resolve(Map.of("user_ip", 42), "bff", TRUSTED)).isNull();
        assertThat(TrustedUserIps.resolve(Map.of("user_ip", "2001:db8::1"), "bff", TRUSTED)).isEqualTo("2001:db8::1");
    }

    @Test
    void shouldNormalizeClientIds() {
        assertThat(TrustedUserIps.normalize(Arrays.asList(" bff ", "", null))).containsExactly("bff");
        assertThat(TrustedUserIps.normalize(null)).isEmpty();
    }
}
