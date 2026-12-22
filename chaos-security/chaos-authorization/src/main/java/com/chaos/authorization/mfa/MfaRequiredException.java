package com.chaos.authorization.mfa;

import java.time.Duration;
import java.util.List;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;

/**
 * 第一步验证已通过，需要提交第二步验证码。token 端点返回 {@code mfa_required} 与 {@code mfa_token}。
 *
 * @author Michael
 * @since 4.4.0
 */
public class MfaRequiredException extends OAuth2AuthenticationException {

    /** 错误码：需要第二步验证。 */
    public static final String MFA_REQUIRED = "mfa_required";

    /** 错误码：策略要求第二步验证，但用户没有绑定任何方式。 */
    public static final String MFA_ENROLLMENT_REQUIRED = "mfa_enrollment_required";

    private static final long serialVersionUID = 1L;

    private final transient MfaChallenge challenge;
    private final List<String> methods;
    private final Duration ttl;

    MfaRequiredException(MfaChallenge challenge, List<String> methods, Duration ttl) {
        super(new OAuth2Error(MFA_REQUIRED, "second factor is required", null));
        this.challenge = challenge;
        this.methods = List.copyOf(methods);
        this.ttl = ttl;
    }

    public MfaChallenge challenge() {
        return challenge;
    }

    /**
     * 用户已绑定的方式。
     */
    public List<String> methods() {
        return methods;
    }

    public Duration ttl() {
        return ttl;
    }
}
