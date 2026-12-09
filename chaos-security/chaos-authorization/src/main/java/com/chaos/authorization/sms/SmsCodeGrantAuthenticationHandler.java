package com.chaos.authorization.sms;

import com.chaos.authorization.core.ChaosAuthorizationUserService;
import com.chaos.authorization.grant.ChaosAuthorizationGrantTypes;
import com.chaos.authorization.grant.ChaosGrantAuthenticationHandler;
import com.chaos.authorization.password.LoginFailureLimiter;
import com.chaos.security.api.auth.LoginUser;
import java.util.Map;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;

/**
 * 默认手机号验证码 {@code grant_type=sms_code} 认证处理器（支持多租户参数与防暴力枚举锁定保护）。
 *
 * @author Michael
 * @since 1.0.0
 */
public class SmsCodeGrantAuthenticationHandler implements ChaosGrantAuthenticationHandler {

    private static final String MOBILE = "mobile";

    private static final String CODE = "code";

    private static final String TENANT_ID = "tenant_id";

    private static final String TENANT_ID_CAMEL = "tenantId";

    private static final String TENANT_CODE = "tenant_code";

    private static final String TENANT_CODE_CAMEL = "tenantCode";

    private final ChaosAuthorizationUserService userService;

    private final SmsCodeVerifier smsCodeVerifier;

    private final LoginFailureLimiter loginFailureLimiter;

    /**
     * 创建不带登录失败锁定的手机号验证码登录处理器。
     */
    public SmsCodeGrantAuthenticationHandler(
            ChaosAuthorizationUserService userService,
            SmsCodeVerifier smsCodeVerifier) {
        this(userService, smsCodeVerifier, null);
    }

    /**
     * 创建集成防暴力枚举失败锁定的手机号验证码登录处理器。
     *
     * @param userService 业务身份加载服务
     * @param smsCodeVerifier 短信验证码校验器
     * @param loginFailureLimiter 登录失败锁定器，可为 {@code null}
     */
    public SmsCodeGrantAuthenticationHandler(
            ChaosAuthorizationUserService userService,
            SmsCodeVerifier smsCodeVerifier,
            LoginFailureLimiter loginFailureLimiter) {
        this.userService = userService;
        this.smsCodeVerifier = smsCodeVerifier;
        this.loginFailureLimiter = loginFailureLimiter;
    }

    /**
     * 返回 {@code sms_code} 授权模式标识。
     */
    @Override
    public AuthorizationGrantType grantType() {
        return ChaosAuthorizationGrantTypes.SMS_CODE;
    }

    /**
     * 校验验证码之前原子占用尝试名额，并发猜码无法同时越过阈值；验证码错误时名额保留，即计为一次失败。
     */
    private void acquireAttempt(String mobileLockKey, String tenantLockKey) {
        if (loginFailureLimiter == null) {
            return;
        }
        if (loginFailureLimiter.tryAcquireAttempt(mobileLockKey)) {
            if (tenantLockKey.equals(mobileLockKey) || loginFailureLimiter.tryAcquireAttempt(tenantLockKey)) {
                return;
            }
            loginFailureLimiter.releaseAttempt(mobileLockKey);
        }
        throw new OAuth2AuthenticationException(new OAuth2Error(
                OAuth2ErrorCodes.INVALID_GRANT,
                "too many failed sms verification attempts, please try again later",
                null
        ));
    }

    private void releaseAttempt(String mobileLockKey, String tenantLockKey) {
        if (loginFailureLimiter == null) {
            return;
        }
        loginFailureLimiter.releaseAttempt(mobileLockKey);
        if (!tenantLockKey.equals(mobileLockKey)) {
            loginFailureLimiter.releaseAttempt(tenantLockKey);
        }
    }

    /**
     * 校验手机号锁定状态与短信验证码，并在通过后按租户和手机号加载登录用户。
     */
    @Override
    public LoginUser authenticate(Map<String, Object> parameters) {
        String mobile = required(parameters, MOBILE).trim();
        String code = required(parameters, CODE);
        String tenant = optionalTenant(parameters);
        String lockMobile = lockMobile(mobile);
        String mobileLockKey = "sms:" + lockMobile;
        String tenantLockKey = tenant.isEmpty() ? mobileLockKey : "sms:" + tenant + ":" + lockMobile;
        acquireAttempt(mobileLockKey, tenantLockKey);
        boolean verified;
        try {
            verified = smsCodeVerifier.verify(tenant, mobile, code);
        } catch (RuntimeException ex) {
            releaseAttempt(mobileLockKey, tenantLockKey);
            throw ex;
        }
        if (!verified) {
            throw new OAuth2AuthenticationException(new OAuth2Error(
                    OAuth2ErrorCodes.INVALID_GRANT,
                    "invalid sms code",
                    null
            ));
        }
        if (loginFailureLimiter != null) {
            loginFailureLimiter.reset(mobileLockKey);
            if (!tenantLockKey.equals(mobileLockKey)) {
                loginFailureLimiter.reset(tenantLockKey);
            }
        }
        try {
            return userService.loadByMobile(tenant, mobile);
        } catch (AuthenticationServiceException ex) {
            throw new OAuth2AuthenticationException(new OAuth2Error(
                    OAuth2ErrorCodes.SERVER_ERROR, "Authentication service temporarily unavailable", null), ex);
        } catch (OAuth2AuthenticationException ex) {
            throw ex;
        } catch (AuthenticationException ex) {
            throw new OAuth2AuthenticationException(new OAuth2Error(
                    OAuth2ErrorCodes.INVALID_GRANT, "mobile user is unavailable", null), ex);
        }
    }

    /**
     * 失败锁定 key 与验证码存储使用同一手机号规范化规则，避免 {@code 138-0013-8000}、{@code 1 3800138000}
     * 等写法各自拥有一份失败名额；规范化后为空（非数字标识）时退回原值。
     */
    private static String lockMobile(String mobile) {
        String normalized = DefaultSmsCodeService.normalizeMobile(mobile);
        return normalized.isEmpty() ? mobile : normalized;
    }

    private String required(Map<String, Object> parameters, String name) {
        Object value = parameters.get(name);
        if (value instanceof String text && !text.isBlank()) {
            return text;
        }
        throw new OAuth2AuthenticationException(new OAuth2Error(
                OAuth2ErrorCodes.INVALID_REQUEST,
                "parameter is required: " + name,
                null
        ));
    }

    private String optionalTenant(Map<String, Object> parameters) {
        String tenantId = optional(parameters, TENANT_ID);
        if (!tenantId.isEmpty()) {
            return tenantId;
        }
        tenantId = optional(parameters, TENANT_ID_CAMEL);
        if (!tenantId.isEmpty()) {
            return tenantId;
        }
        String tenantCode = optional(parameters, TENANT_CODE);
        if (!tenantCode.isEmpty()) {
            return tenantCode;
        }
        return optional(parameters, TENANT_CODE_CAMEL);
    }

    private String optional(Map<String, Object> parameters, String name) {
        Object value = parameters.get(name);
        if (value instanceof String text && !text.isBlank()) {
            return text.trim();
        }
        return "";
    }
}
