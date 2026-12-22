package com.chaos.authorization.mfa;

import com.chaos.authorization.code.VerificationCodeLoginSupport;
import com.chaos.authorization.core.ChaosAuthorizationUserService;
import com.chaos.authorization.grant.ChaosAuthorizationGrantTypes;
import com.chaos.authorization.grant.ChaosGrantAuthenticationHandler;
import com.chaos.security.api.auth.LoginUser;
import java.util.Map;
import java.util.Objects;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;

/**
 * 第二步验证：参数 {@code mfa_token}、{@code code}，可选 {@code mfa_method}（默认 {@code totp}）。
 *
 * @author Michael
 * @since 4.4.0
 */
public class MfaGrantAuthenticationHandler implements ChaosGrantAuthenticationHandler {

    private static final String MFA_TOKEN = "mfa_token";

    private static final String MFA_METHOD = "mfa_method";

    private final MfaLoginGate gate;
    private final ChaosAuthorizationUserService userService;

    public MfaGrantAuthenticationHandler(MfaLoginGate gate, ChaosAuthorizationUserService userService) {
        this.gate = Objects.requireNonNull(gate, "gate");
        this.userService = Objects.requireNonNull(userService, "userService");
    }

    @Override
    public AuthorizationGrantType grantType() {
        return ChaosAuthorizationGrantTypes.MFA;
    }

    @Override
    public LoginUser authenticate(Map<String, Object> parameters) {
        throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_CLIENT,
                "client is required for the second factor", null));
    }

    @Override
    public LoginUser authenticate(Map<String, Object> parameters, String clientId) {
        String method = parameters.get(MFA_METHOD) instanceof String text && !text.isBlank()
                ? text.trim() : TotpSecondFactor.METHOD;
        LoginUser user = gate.verify(VerificationCodeLoginSupport.required(parameters, MFA_TOKEN), method,
                VerificationCodeLoginSupport.code(parameters).trim(), clientId);
        try {
            // 两步之间账号可能被停用或调整权限，支持重新加载时使用最新状态
            return userService.loadByUserId(MfaChallenge.tenant(user), user.userId()).orElse(user);
        } catch (OAuth2AuthenticationException e) {
            throw e;
        } catch (AuthenticationException e) {
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_GRANT,
                    "account is unavailable", null), e);
        }
    }
}
