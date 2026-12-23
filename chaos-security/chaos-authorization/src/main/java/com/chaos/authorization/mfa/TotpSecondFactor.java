package com.chaos.authorization.mfa;

import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.mfa.Totp;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * 动态口令。同一用户的同一时间步只接受一次，防止口令被旁观者重复使用。
 *
 * @author Michael
 * @since 4.4.0
 */
public final class TotpSecondFactor implements SecondFactor {

    /** 方式名称。 */
    public static final String METHOD = "totp";

    /** 一个口令最多在三个时间步内有效，占用记录需要保留更久。 */
    private static final Duration REPLAY_WINDOW = Duration.ofSeconds(Totp.PERIOD_SECONDS * 4L);

    private final TotpSecretSource secretSource;
    private final MfaChallengeStore store;
    private final Clock clock;

    public TotpSecondFactor(TotpSecretSource secretSource, MfaChallengeStore store, Clock clock) {
        this.secretSource = Objects.requireNonNull(secretSource, "secretSource");
        this.store = Objects.requireNonNull(store, "store");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public String method() {
        return METHOD;
    }

    @Override
    public boolean isEnrolled(LoginUser user) {
        return secretSource.findSecret(MfaChallenge.tenant(user), user.userId()).isPresent();
    }

    @Override
    public boolean verify(LoginUser user, String code) {
        Optional<String> secret = secretSource.findSecret(MfaChallenge.tenant(user), user.userId());
        if (secret.isEmpty()) {
            return false;
        }
        OptionalLong step = Totp.match(secret.get(), code, clock.instant());
        return step.isPresent() && store.claimOnce(
                METHOD + ":" + MfaChallenge.tenant(user) + ":" + user.userId() + ":" + step.getAsLong(), REPLAY_WINDOW);
    }
}
