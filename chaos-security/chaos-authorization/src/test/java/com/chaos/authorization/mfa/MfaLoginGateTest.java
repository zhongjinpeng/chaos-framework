package com.chaos.authorization.mfa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.chaos.authorization.password.InMemoryLoginFailureLimiter;
import com.chaos.authorization.password.LoginFailureLimiter;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.mfa.Totp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;

class MfaLoginGateTest {

    private static final LoginUser USER = new LoginUser("1", "alice", "t1", Set.of(), Set.of());

    private final MutableClock clock = new MutableClock();
    private final String secret = Totp.generateSecret();
    private final MfaChallengeStore store = new InMemoryMfaChallengeStore(clock);
    private final LoginFailureLimiter limiter = new InMemoryLoginFailureLimiter(4, Duration.ofMinutes(10), 100);

    @Test
    void correctCodeShouldCompleteLoginOnce() {
        MfaLoginGate gate = gate(SecondFactorPolicy.Decision.WHEN_ENROLLED, true);
        String token = challenge(gate);
        assertThat(gate.verify(token, "totp", code(0), "web")).isEqualTo(USER);
        assertThatThrownBy(() -> gate.verify(token, "totp", code(1), "web")).hasMessageContaining("mfa_token");

        // 同一口令不能用于另一次登录
        String another = challenge(gate);
        assertThatThrownBy(() -> gate.verify(another, "totp", code(0), "web")).hasMessageContaining("invalid second");
    }

    @Test
    void challengeShouldBeBoundToClientAndExpire() {
        MfaLoginGate gate = gate(SecondFactorPolicy.Decision.WHEN_ENROLLED, true);
        String token = challenge(gate);
        assertThatThrownBy(() -> gate.verify(token, "totp", code(0), "other")).hasMessageContaining("mfa_token");
        clock.now = clock.now.plus(Duration.ofMinutes(5));
        assertThatThrownBy(() -> gate.verify(token, "totp", code(0), "web")).hasMessageContaining("mfa_token");
    }

    @Test
    void attemptsShouldBeLimitedPerLoginAndPerUser() {
        MfaLoginGate gate = gate(SecondFactorPolicy.Decision.WHEN_ENROLLED, true);
        String token = challenge(gate);
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> gate.verify(token, "totp", "000000x", "web"))
                    .hasMessageContaining("invalid second");
        }
        assertThatThrownBy(() -> gate.verify(token, "totp", code(0), "web")).hasMessageContaining("mfa_token");

        // 重新登录得到新的 mfa_token 也不能绕过按用户的限制
        String another = challenge(gate);
        assertThatThrownBy(() -> gate.verify(another, "totp", "000000x", "web")).hasMessageContaining("invalid second");
        assertThatThrownBy(() -> gate.verify(another, "totp", code(0), "web")).hasMessageContaining("too many");
    }

    @Test
    void policyShouldDecideWhetherSecondFactorIsNeeded() {
        gate(SecondFactorPolicy.Decision.SKIP, true).check(USER, "password", "web");
        gate(SecondFactorPolicy.Decision.WHEN_ENROLLED, false).check(USER, "password", "web");
        OAuth2AuthenticationException rejected = catchThrowableOfType(OAuth2AuthenticationException.class,
                () -> gate(SecondFactorPolicy.Decision.REQUIRED, false).check(USER, "password", "web"));
        assertThat(rejected.getError().getErrorCode()).isEqualTo("mfa_enrollment_required");
    }

    private MfaLoginGate gate(SecondFactorPolicy.Decision decision, boolean enrolled) {
        TotpSecretSource source = (tenant, user) -> enrolled ? Optional.of(secret) : Optional.empty();
        return new MfaLoginGate(List.of(new TotpSecondFactor(source, store, clock)), (user, grant, client) -> decision,
                store, limiter, Duration.ofMinutes(5), 3, clock);
    }

    private static String challenge(MfaLoginGate gate) {
        MfaRequiredException required = catchThrowableOfType(MfaRequiredException.class,
                () -> gate.check(USER, "password", "web"));
        assertThat(required.methods()).containsExactly("totp");
        return required.challenge().id();
    }

    private String code(int offset) {
        return Totp.generate(secret, clock.instant().plusSeconds(30L * offset));
    }

    private static final class MutableClock extends Clock {

        private Instant now = Instant.parse("2026-12-21T00:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
