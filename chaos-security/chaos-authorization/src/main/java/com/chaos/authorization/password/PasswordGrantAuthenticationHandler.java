package com.chaos.authorization.password;

import com.chaos.authorization.captcha.CaptchaService;
import com.chaos.authorization.core.ChaosAuthorizationUserService;
import com.chaos.authorization.grant.ChaosAuthorizationGrantTypes;
import com.chaos.authorization.grant.ChaosGrantAuthenticationHandler;
import com.chaos.security.api.auth.LoginUser;
import java.util.Locale;
import java.util.Map;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;

/**
 * 默认用户名密码 grant_type 处理器。
 *
 * @author Michael
 * @since 1.0.0
 */
public class PasswordGrantAuthenticationHandler implements ChaosGrantAuthenticationHandler {

    private static final String USERNAME = "username";

    private static final String PASSWORD = "password";

    private static final String CAPTCHA_ID = "captcha_id";

    private static final String CAPTCHA_CODE = "captcha_code";

    private static final String TENANT_ID = "tenant_id";

    private static final String TENANT_ID_CAMEL = "tenantId";

    private static final String TENANT_CODE = "tenant_code";

    private static final String TENANT_CODE_CAMEL = "tenantCode";

    private static final String INVALID_CREDENTIALS_DESCRIPTION =
            "username or password is invalid";

    private final ChaosAuthorizationUserService userService;

    private final CaptchaService captchaService;

    private final LoginFailureLimiter loginFailureLimiter;

    private final boolean globalAccountLockEnabled;

    /**
     * 创建用户名密码登录处理器。
     */
    public PasswordGrantAuthenticationHandler(ChaosAuthorizationUserService userService) {
        this(userService, null);
    }

    /**
     * 创建可选图形验证码校验的用户名密码登录处理器。
     */
    public PasswordGrantAuthenticationHandler(
            ChaosAuthorizationUserService userService,
            CaptchaService captchaService) {
        this(userService, captchaService, null);
    }

    /**
     * 创建带图形验证码和登录失败锁定的用户名密码登录处理器。
     *
     * @param userService 业务身份服务
     * @param captchaService 图形验证码服务，可为空
     * @param loginFailureLimiter 登录失败限制器，可为空（不锁定）
     */
    public PasswordGrantAuthenticationHandler(
            ChaosAuthorizationUserService userService,
            CaptchaService captchaService,
            LoginFailureLimiter loginFailureLimiter) {
        this(userService, captchaService, loginFailureLimiter, true);
    }

    /**
     * 创建可关闭“全局账号键”的用户名密码登录处理器。
     *
     * <p>全局账号键（{@link #accountLockKey(String)}）只按登录名计数，不含租户。登录名只在租户内唯一的多租户
     * IAM 场景里，它会把所有租户的同名账号一起锁住，应当关闭（{@code chaos.authorization.login-lock.global-account-lock-enabled=false}）；
     * 关闭后只按“租户 + 登录名”计数，业务身份服务必须拒绝不存在的租户，否则攻击者每次换一个租户值就能绕过锁定。</p>
     *
     * @param userService 业务身份服务
     * @param captchaService 图形验证码服务，可为空
     * @param loginFailureLimiter 登录失败限制器，可为空（不锁定）
     * @param globalAccountLockEnabled 是否同时按不含租户的全局账号键计数
     * @since 4.4.0
     */
    public PasswordGrantAuthenticationHandler(
            ChaosAuthorizationUserService userService,
            CaptchaService captchaService,
            LoginFailureLimiter loginFailureLimiter,
            boolean globalAccountLockEnabled) {
        this.userService = userService;
        this.captchaService = captchaService;
        this.loginFailureLimiter = loginFailureLimiter;
        this.globalAccountLockEnabled = globalAccountLockEnabled;
    }

    /**
     * 返回 password grant_type。
     */
    @Override
    public AuthorizationGrantType grantType() {
        return ChaosAuthorizationGrantTypes.PASSWORD;
    }

    /**
     * 校验用户名和密码参数，并委托业务身份服务认证。
     */
    @Override
    public LoginUser authenticate(Map<String, Object> parameters) {
        String username = required(parameters, USERNAME);
        String password = required(parameters, PASSWORD);
        verifyCaptcha(parameters);
        String tenant = optionalTenant(parameters);
        String lockKey = lockKey(tenant, username);
        // 关闭全局账号键时为 null，后续的占用、退还、清零都跳过它。
        String accountLockKey = globalAccountLockEnabled ? accountLockKey(username) : null;
        // 校验密码之前先原子占用尝试名额：锁定期内不再调用业务身份服务，并发请求也无法同时越过阈值。
        acquireAttempt(lockKey, accountLockKey);
        LoginUser user;
        try {
            user = userService.authenticateByUsername(tenant, username, password);
        } catch (RuntimeException ex) {
            if (loginFailureLimiter != null
                    && !(ex instanceof BadCredentialsException || ex instanceof UsernameNotFoundException)) {
                // 只有凭据错误计为失败，基础设施故障退还名额。
                loginFailureLimiter.releaseAttempt(lockKey);
                if (accountLockKey != null) {
                    loginFailureLimiter.releaseAttempt(accountLockKey);
                }
            }
            if (ex instanceof AuthenticationServiceException) {
                throw new OAuth2AuthenticationException(new OAuth2Error(
                        OAuth2ErrorCodes.SERVER_ERROR, "Authentication service temporarily unavailable", null), ex);
            }
            if (ex instanceof AuthenticationException
                    && !(ex instanceof OAuth2AuthenticationException)) {
                throw new OAuth2AuthenticationException(new OAuth2Error(
                        OAuth2ErrorCodes.INVALID_GRANT,
                        INVALID_CREDENTIALS_DESCRIPTION,
                        null
                ), ex);
            }
            throw ex;
        }
        if (loginFailureLimiter != null) {
            loginFailureLimiter.reset(lockKey);
            if (accountLockKey != null) {
                loginFailureLimiter.reset(accountLockKey);
            }
        }
        return user;
    }

    private void acquireAttempt(String lockKey, String accountLockKey) {
        if (loginFailureLimiter == null) {
            return;
        }
        if (loginFailureLimiter.tryAcquireAttempt(lockKey)) {
            if (accountLockKey == null || loginFailureLimiter.tryAcquireAttempt(accountLockKey)) {
                return;
            }
            loginFailureLimiter.releaseAttempt(lockKey);
        }
        throw new OAuth2AuthenticationException(new OAuth2Error(
                OAuth2ErrorCodes.INVALID_GRANT,
                "too many failed login attempts, please try again later",
                null
        ));
    }

    /**
     * 按"租户 + 用户名"生成锁定 key，用户名忽略大小写，避免通过大小写变体绕过计数。
     *
     * <p>两类 key 使用不同前缀：否则客户端传 {@code tenant_id=*} 时租户 key 与账号 key 相同，
     * 一次失败被计两次，锁定阈值减半。</p>
     *
     * <p>管理员解锁账号时用它定位要清零的计数，不要自行拼接。</p>
     *
     * @param tenant 登录时提交的租户标识，未提交时为空串
     * @param username 登录名
     * @return 传给 {@link LoginFailureLimiter} 的 key
     */
    public static String lockKey(String tenant, String username) {
        return "t:" + tenant + ":" + username.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 只按用户名生成的锁定 key。
     *
     * <p>租户取自客户端参数（{@code tenant_id}/{@code tenantCode} 等任意一个），攻击者每次换一个租户值就能得到全新的
     * "租户 + 用户名"计数器，单租户部署或业务身份服务宽松处理租户时锁定完全失效。同时累计用户名维度的失败次数，
     * 任一维度达到阈值都会锁定。</p>
     *
     * @param username 登录名
     * @return 传给 {@link LoginFailureLimiter} 的 key
     */
    public static String accountLockKey(String username) {
        return "a:" + username.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 管理员解锁账号：清除“租户 + 登录名”计数，并按需清除不含租户的全局账号键。
     *
     * <p>登录时客户端可以用租户 ID 或租户编码提交租户，两种写法对应不同的计数键，解锁时把该租户可能出现的标识
     * 都传进来；未提交租户时的空租户键总会一并清除。{@code includeGlobal=true} 时同时清除
     * {@link #accountLockKey(String)}：全局键不区分租户，清除它等于解除所有租户同名账号的全局锁定，
     * 关闭了全局账号键（{@code global-account-lock-enabled=false}）的部署传 {@code true} 可顺带清掉升级前遗留的全局键。</p>
     *
     * @param limiter 登录失败限制器，为 {@code null} 时不做任何事
     * @param username 登录名
     * @param includeGlobal 是否同时清除全局账号键
     * @param tenants 登录时可能提交的租户标识（租户 ID、租户编码），可为空
     * @since 4.4.0
     */
    public static void unlock(
            LoginFailureLimiter limiter, String username, boolean includeGlobal, String... tenants) {
        if (limiter == null || username == null || username.isBlank()) {
            return;
        }
        java.util.Set<String> keys = new java.util.LinkedHashSet<>();
        keys.add(lockKey("", username));
        if (tenants != null) {
            for (String tenant : tenants) {
                if (tenant != null && !tenant.isBlank()) {
                    keys.add(lockKey(tenant.trim(), username));
                }
            }
        }
        if (includeGlobal) {
            keys.add(accountLockKey(username));
        }
        keys.forEach(limiter::reset);
    }

    /**
     * 实例方法形式的 {@link #unlock(LoginFailureLimiter, String, boolean, String...)}，使用本处理器的限制器。
     *
     * @param username 登录名
     * @param includeGlobal 是否同时清除全局账号键
     * @param tenants 登录时可能提交的租户标识
     * @since 4.4.0
     */
    public void unlock(String username, boolean includeGlobal, String... tenants) {
        unlock(loginFailureLimiter, username, includeGlobal, tenants);
    }

    private void verifyCaptcha(Map<String, Object> parameters) {
        if (captchaService == null) {
            return;
        }
        String captchaId = required(parameters, CAPTCHA_ID);
        String captchaCode = required(parameters, CAPTCHA_CODE);
        if (!captchaService.verify(captchaId, captchaCode)) {
            throw new OAuth2AuthenticationException(new OAuth2Error(
                    "invalid_captcha",
                    "captcha is invalid or expired",
                    null
            ));
        }
    }

    /**
     * 读取必填字符串参数。
     */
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

    /**
     * 解析租户标识。优先读取 {@code tenant_id}/{@code tenantId};
     * 未提交时读取 {@code tenant_code}/{@code tenantCode}。
     */
    private String optionalTenant(Map<String, Object> parameters) {
        String tenantId = optional(parameters, TENANT_ID);
        if (!tenantId.isBlank()) {
            return tenantId;
        }
        tenantId = optional(parameters, TENANT_ID_CAMEL);
        if (!tenantId.isBlank()) {
            return tenantId;
        }
        String tenantCode = optional(parameters, TENANT_CODE);
        if (!tenantCode.isBlank()) {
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
