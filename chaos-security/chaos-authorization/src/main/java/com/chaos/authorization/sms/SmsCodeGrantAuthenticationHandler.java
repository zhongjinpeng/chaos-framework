package com.chaos.authorization.sms;

import com.chaos.authorization.code.VerificationCodeLoginSupport;
import com.chaos.authorization.core.ChaosAuthorizationUserService;
import com.chaos.authorization.grant.ChaosAuthorizationGrantTypes;
import com.chaos.authorization.grant.ChaosGrantAuthenticationHandler;
import com.chaos.authorization.password.LoginFailureLimiter;
import com.chaos.security.api.auth.LoginUser;
import java.util.Map;
import org.springframework.security.oauth2.core.AuthorizationGrantType;

/**
 * 默认手机号验证码 {@code grant_type=sms_code} 认证处理器（支持多租户参数与防暴力枚举锁定保护）。
 *
 * <p>失败锁定、核验与错误映射由 {@link VerificationCodeLoginSupport} 实现，与 {@code email_code} 一致。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class SmsCodeGrantAuthenticationHandler implements ChaosGrantAuthenticationHandler {

    private static final String MOBILE = "mobile";

    private static final String CHANNEL = "sms";

    private final ChaosAuthorizationUserService userService;

    private final SmsCodeVerifier smsCodeVerifier;

    private final VerificationCodeLoginSupport loginSupport;

    /**
     * 创建不带登录失败锁定的手机号验证码登录处理器。
     *
     * @param userService 业务身份加载服务
     * @param smsCodeVerifier 短信验证码校验器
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
        this.loginSupport = new VerificationCodeLoginSupport(loginFailureLimiter, CHANNEL);
    }

    /**
     * 返回 {@code sms_code} 授权模式标识。
     */
    @Override
    public AuthorizationGrantType grantType() {
        return ChaosAuthorizationGrantTypes.SMS_CODE;
    }

    /**
     * 校验手机号锁定状态与短信验证码，并在通过后按租户和手机号加载登录用户。
     */
    @Override
    public LoginUser authenticate(Map<String, Object> parameters) {
        String mobile = VerificationCodeLoginSupport.required(parameters, MOBILE).trim();
        String code = VerificationCodeLoginSupport.code(parameters);
        String tenant = VerificationCodeLoginSupport.optionalTenant(parameters);
        return loginSupport.authenticate(
                tenant,
                lockMobile(mobile),
                () -> smsCodeVerifier.verify(tenant, mobile, code),
                () -> userService.loadByMobile(tenant, mobile),
                "mobile user is unavailable");
    }

    /**
     * 失败锁定 key 与验证码存储使用同一手机号规范化规则，避免 {@code 138-0013-8000}、{@code 1 3800138000}
     * 等写法各自拥有一份失败名额；规范化后为空（非数字标识）时退回原值。
     */
    private static String lockMobile(String mobile) {
        String normalized = DefaultSmsCodeService.normalizeMobile(mobile);
        return normalized.isEmpty() ? mobile : normalized;
    }
}
