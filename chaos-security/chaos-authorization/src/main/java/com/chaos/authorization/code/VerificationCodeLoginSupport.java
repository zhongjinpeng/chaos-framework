package com.chaos.authorization.code;

import com.chaos.authorization.password.LoginFailureLimiter;
import com.chaos.security.api.auth.LoginUser;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;

/**
 * 验证码登录（{@code sms_code}、{@code email_code} 等）的共用流程：失败锁定、一次性核验、加载用户与错误映射。
 *
 * <p>核验前按 {@code <渠道>:<地址>} 与 {@code <渠道>:<租户>:<地址>} 两个维度原子占用失败名额，并发猜码无法同时越过阈值；
 * 验证码错误时名额保留（计为一次失败），核验通过后清零。</p>
 *
 * @author Michael
 * @since 4.3.0
 */
public final class VerificationCodeLoginSupport {

    private static final String CODE = "code";

    private static final String TENANT_ID = "tenant_id";

    private static final String TENANT_ID_CAMEL = "tenantId";

    private static final String TENANT_CODE = "tenant_code";

    private static final String TENANT_CODE_CAMEL = "tenantCode";

    private final LoginFailureLimiter loginFailureLimiter;

    private final String channel;

    /**
     * 创建验证码登录流程。
     *
     * @param loginFailureLimiter 登录失败锁定器，可为 {@code null}
     * @param channel 渠道名，用于锁定 key 与错误描述，例如 {@code sms}、{@code email}
     */
    public VerificationCodeLoginSupport(LoginFailureLimiter loginFailureLimiter, String channel) {
        this.loginFailureLimiter = loginFailureLimiter;
        this.channel = channel;
    }

    /**
     * 执行验证码登录。
     *
     * @param tenant 租户标识，可为空字符串
     * @param lockTarget 用于失败锁定的规范化地址
     * @param verification 验证码核验动作
     * @param userLoader 核验通过后加载登录用户
     * @param userUnavailableMessage 用户不存在或不可用时的 OAuth2 错误描述
     * @return 登录用户
     * @throws OAuth2AuthenticationException 失败次数过多、验证码错误或用户不可用
     */
    public LoginUser authenticate(
            String tenant,
            String lockTarget,
            BooleanSupplier verification,
            Supplier<LoginUser> userLoader,
            String userUnavailableMessage) {
        String targetLockKey = channel + ":" + lockTarget;
        String tenantLockKey = tenant.isEmpty() ? targetLockKey : channel + ":" + tenant + ":" + lockTarget;
        acquireAttempt(targetLockKey, tenantLockKey);
        boolean verified;
        try {
            verified = verification.getAsBoolean();
        } catch (RuntimeException ex) {
            releaseAttempt(targetLockKey, tenantLockKey);
            throw ex;
        }
        if (!verified) {
            throw new OAuth2AuthenticationException(new OAuth2Error(
                    OAuth2ErrorCodes.INVALID_GRANT, "invalid " + channel + " code", null));
        }
        if (loginFailureLimiter != null) {
            loginFailureLimiter.reset(targetLockKey);
            if (!tenantLockKey.equals(targetLockKey)) {
                loginFailureLimiter.reset(tenantLockKey);
            }
        }
        try {
            return userLoader.get();
        } catch (AuthenticationServiceException ex) {
            throw new OAuth2AuthenticationException(new OAuth2Error(
                    OAuth2ErrorCodes.SERVER_ERROR, "Authentication service temporarily unavailable", null), ex);
        } catch (OAuth2AuthenticationException ex) {
            throw ex;
        } catch (AuthenticationException ex) {
            throw new OAuth2AuthenticationException(new OAuth2Error(
                    OAuth2ErrorCodes.INVALID_GRANT, userUnavailableMessage, null), ex);
        }
    }

    /**
     * 读取必填的验证码参数 {@code code}。
     *
     * @param parameters token 请求参数
     * @return 验证码
     */
    public static String code(Map<String, Object> parameters) {
        return required(parameters, CODE);
    }

    /**
     * 读取必填参数。
     *
     * @param parameters token 请求参数
     * @param name 参数名
     * @return 参数值
     * @throws OAuth2AuthenticationException 参数缺失或为空（{@code invalid_request}）
     */
    public static String required(Map<String, Object> parameters, String name) {
        Object value = parameters.get(name);
        if (value instanceof String text && !text.isBlank()) {
            return text;
        }
        throw new OAuth2AuthenticationException(new OAuth2Error(
                OAuth2ErrorCodes.INVALID_REQUEST, "parameter is required: " + name, null));
    }

    /**
     * 读取可选的租户参数，依次取 {@code tenant_id}、{@code tenantId}、{@code tenant_code}、{@code tenantCode}。
     *
     * @param parameters token 请求参数
     * @return 租户标识，未传时为空字符串
     */
    public static String optionalTenant(Map<String, Object> parameters) {
        for (String name : new String[] {TENANT_ID, TENANT_ID_CAMEL, TENANT_CODE, TENANT_CODE_CAMEL}) {
            Object value = parameters.get(name);
            if (value instanceof String text && !text.isBlank()) {
                return text.trim();
            }
        }
        return "";
    }

    private void acquireAttempt(String targetLockKey, String tenantLockKey) {
        if (loginFailureLimiter == null) {
            return;
        }
        if (loginFailureLimiter.tryAcquireAttempt(targetLockKey)) {
            if (tenantLockKey.equals(targetLockKey) || loginFailureLimiter.tryAcquireAttempt(tenantLockKey)) {
                return;
            }
            loginFailureLimiter.releaseAttempt(targetLockKey);
        }
        throw new OAuth2AuthenticationException(new OAuth2Error(
                OAuth2ErrorCodes.INVALID_GRANT,
                "too many failed " + channel + " verification attempts, please try again later",
                null));
    }

    private void releaseAttempt(String targetLockKey, String tenantLockKey) {
        if (loginFailureLimiter == null) {
            return;
        }
        loginFailureLimiter.releaseAttempt(targetLockKey);
        if (!tenantLockKey.equals(targetLockKey)) {
            loginFailureLimiter.releaseAttempt(tenantLockKey);
        }
    }
}
