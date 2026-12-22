package com.chaos.authorization.mfa;

import com.chaos.authorization.password.LoginFailureLimiter;
import com.chaos.security.api.auth.LoginUser;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;

/**
 * 两步验证：第一步通过后按策略签发待验证的登录，第二步校验通过后才签发令牌。
 *
 * <p>尝试次数同时按单次登录与用户限制：知道密码的攻击者反复重新登录也不能无限猜测验证码。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public final class MfaLoginGate {

    private static final SecureRandom RANDOM = new SecureRandom();

    private static final int TOKEN_BYTES = 32;

    private final Map<String, SecondFactor> factors = new LinkedHashMap<>();
    private final SecondFactorPolicy policy;
    private final MfaChallengeStore store;
    private final LoginFailureLimiter failureLimiter;
    private final Duration ttl;
    private final int maxAttempts;
    private final Clock clock;

    /**
     * @param factors        支持的方式
     * @param policy         策略
     * @param store          短期状态存储
     * @param failureLimiter 按用户限制失败次数，可为 {@code null}
     * @param ttl            第二步的有效期
     * @param maxAttempts    一次登录最多尝试的次数
     * @param clock          时钟
     */
    public MfaLoginGate(List<? extends SecondFactor> factors, SecondFactorPolicy policy, MfaChallengeStore store,
                        LoginFailureLimiter failureLimiter, Duration ttl, int maxAttempts, Clock clock) {
        for (SecondFactor factor : factors) {
            if (this.factors.put(factor.method(), factor) != null) {
                throw new IllegalArgumentException("duplicate second factor: " + factor.method());
            }
        }
        this.policy = Objects.requireNonNull(policy, "policy");
        this.store = Objects.requireNonNull(store, "store");
        this.failureLimiter = failureLimiter;
        this.ttl = Objects.requireNonNull(ttl, "ttl");
        if (ttl.isNegative() || ttl.isZero() || maxAttempts <= 0) {
            throw new IllegalArgumentException("ttl and maxAttempts must be positive");
        }
        this.maxAttempts = maxAttempts;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * 第一步通过后调用，不需要第二步时直接返回。
     *
     * @throws MfaRequiredException          需要第二步验证
     * @throws OAuth2AuthenticationException 策略要求验证但用户没有绑定
     */
    public void check(LoginUser user, String grantType, String clientId) {
        SecondFactorPolicy.Decision decision = policy.decide(user, grantType, clientId);
        if (decision == SecondFactorPolicy.Decision.SKIP) {
            return;
        }
        List<String> methods = factors.values().stream().filter(factor -> factor.isEnrolled(user))
                .map(SecondFactor::method).toList();
        if (methods.isEmpty()) {
            if (decision == SecondFactorPolicy.Decision.WHEN_ENROLLED) {
                return;
            }
            throw new OAuth2AuthenticationException(new OAuth2Error(MfaRequiredException.MFA_ENROLLMENT_REQUIRED,
                    "a second factor must be enrolled before login", null));
        }
        byte[] token = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(token);
        MfaChallenge challenge = new MfaChallenge(Base64.getUrlEncoder().withoutPadding().encodeToString(token), user,
                clientId, grantType, clock.instant().plus(ttl));
        store.save(challenge, ttl);
        throw new MfaRequiredException(challenge, methods, ttl);
    }

    /**
     * 校验第二步。
     *
     * @return 第一步得到的用户
     * @throws OAuth2AuthenticationException 登录已失效、客户端不一致、验证码错误或尝试过多
     */
    LoginUser verify(String token, String method, String code, String clientId) {
        MfaChallenge challenge = store.attempt(token, maxAttempts)
                .filter(found -> found.clientId().equals(clientId))
                .orElseThrow(() -> invalidGrant("mfa_token is invalid or expired"));
        LoginUser user = challenge.user();
        SecondFactor factor = factors.get(method);
        if (factor == null) {
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_REQUEST,
                    "unsupported mfa_method, available: " + factors.keySet(), null));
        }
        String lockKey = "mfa:" + MfaChallenge.tenant(user) + ":" + user.userId();
        if (failureLimiter != null && !failureLimiter.tryAcquireAttempt(lockKey)) {
            throw invalidGrant("too many failed second factor attempts, please try again later");
        }
        boolean verified;
        try {
            verified = factor.verify(user, code);
        } catch (RuntimeException e) {
            if (failureLimiter != null) {
                failureLimiter.releaseAttempt(lockKey);
            }
            throw e;
        }
        if (!verified || !store.remove(token)) {
            throw invalidGrant("invalid second factor code");
        }
        if (failureLimiter != null) {
            failureLimiter.reset(lockKey);
        }
        return user;
    }

    private static OAuth2AuthenticationException invalidGrant(String description) {
        return new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_GRANT, description, null));
    }
}
