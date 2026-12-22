package com.chaos.authorization.external;

import com.chaos.authorization.captcha.CaptchaService;
import com.chaos.authorization.code.VerificationCodeLoginSupport;
import com.chaos.authorization.core.ChaosAuthorizationUserService;
import com.chaos.authorization.grant.ChaosAuthorizationGrantTypes;
import com.chaos.authorization.grant.ChaosGrantAuthenticationHandler;
import com.chaos.authorization.password.LoginFailureLimiter;
import com.chaos.security.api.auth.LoginUser;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;

/**
 * 外部身份登录：参数 {@code provider} 与该身份源要求的凭据。验证通过后由
 * {@link ChaosAuthorizationUserService#loadByExternalIdentity} 找到绑定的本系统账号。
 *
 * @author Michael
 * @since 4.4.0
 */
public class ExternalGrantAuthenticationHandler implements ChaosGrantAuthenticationHandler {

    private static final String PROVIDER = "provider";

    private final Map<String, ExternalIdentityProvider> providers = new LinkedHashMap<>();
    private final ChaosAuthorizationUserService userService;
    private final CaptchaService captchaService;
    private final LoginFailureLimiter failureLimiter;

    /**
     * @param providers      身份源
     * @param userService    用户服务
     * @param captchaService 图形验证码；存在时，以登录名与密码验证的身份源与密码登录一样要求验证码。可为 {@code null}
     * @param failureLimiter 失败次数限制，可为 {@code null}
     */
    public ExternalGrantAuthenticationHandler(List<? extends ExternalIdentityProvider> providers,
                                              ChaosAuthorizationUserService userService,
                                              CaptchaService captchaService,
                                              LoginFailureLimiter failureLimiter) {
        for (ExternalIdentityProvider provider : providers) {
            if (this.providers.put(provider.name(), provider) != null) {
                throw new IllegalArgumentException("duplicate external identity provider: " + provider.name());
            }
        }
        this.userService = userService;
        this.captchaService = captchaService;
        this.failureLimiter = failureLimiter;
    }

    @Override
    public AuthorizationGrantType grantType() {
        return ChaosAuthorizationGrantTypes.EXTERNAL;
    }

    @Override
    public LoginUser authenticate(Map<String, Object> parameters) {
        ExternalIdentityProvider provider = providers.get(VerificationCodeLoginSupport.required(parameters, PROVIDER));
        if (provider == null) {
            throw error(OAuth2ErrorCodes.INVALID_REQUEST, "unknown identity provider", null);
        }
        String tenant = VerificationCodeLoginSupport.optionalTenant(parameters);
        String providerTenant = provider.tenant() == null ? "" : provider.tenant();
        if (!providerTenant.isEmpty()) {
            if (!tenant.isEmpty() && !tenant.equals(providerTenant)) {
                throw error(OAuth2ErrorCodes.INVALID_GRANT, "identity provider does not belong to the tenant", null);
            }
            tenant = providerTenant;
        }
        ExternalIdentity identity = verify(provider, parameters);
        try {
            return userService.loadByExternalIdentity(tenant, identity);
        } catch (OAuth2AuthenticationException e) {
            throw e;
        } catch (AuthenticationServiceException e) {
            throw unavailable(e);
        } catch (AuthenticationException e) {
            throw error(OAuth2ErrorCodes.INVALID_GRANT, "external account is not bound or unavailable", e);
        }
    }

    private ExternalIdentity verify(ExternalIdentityProvider provider, Map<String, Object> parameters) {
        String loginName = provider.loginName(parameters);
        if (captchaService != null && loginName != null && !loginName.isBlank()
                && !captchaService.verify(VerificationCodeLoginSupport.required(parameters, "captcha_id"),
                        VerificationCodeLoginSupport.required(parameters, "captcha_code"))) {
            throw error("invalid_captcha", "captcha is invalid or expired", null);
        }
        String lockKey = failureLimiter == null || loginName == null || loginName.isBlank() ? null
                : "external:" + provider.name() + ":" + loginName.trim().toLowerCase(Locale.ROOT);
        if (lockKey != null && !failureLimiter.tryAcquireAttempt(lockKey)) {
            throw error(OAuth2ErrorCodes.INVALID_GRANT, "too many failed login attempts, please try again later", null);
        }
        ExternalIdentity identity;
        try {
            identity = provider.authenticate(parameters);
        } catch (OAuth2AuthenticationException e) {
            release(lockKey);
            throw e;
        } catch (AuthenticationServiceException e) {
            release(lockKey);
            throw unavailable(e);
        } catch (AuthenticationException e) {
            throw error(OAuth2ErrorCodes.INVALID_GRANT, "external credentials are invalid", e);
        } catch (RuntimeException e) {
            release(lockKey);
            throw e;
        }
        if (lockKey != null) {
            failureLimiter.reset(lockKey);
        }
        return identity;
    }

    private void release(String lockKey) {
        if (lockKey != null) {
            failureLimiter.releaseAttempt(lockKey);
        }
    }

    private static OAuth2AuthenticationException unavailable(AuthenticationException cause) {
        return error(OAuth2ErrorCodes.SERVER_ERROR, "identity provider is temporarily unavailable", cause);
    }

    private static OAuth2AuthenticationException error(String code, String description, Throwable cause) {
        OAuth2Error error = new OAuth2Error(code, description, null);
        return cause == null ? new OAuth2AuthenticationException(error)
                : new OAuth2AuthenticationException(error, cause);
    }
}
