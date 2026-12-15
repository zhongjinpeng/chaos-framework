package com.chaos.authorization.email;

import com.chaos.authorization.code.VerificationCodeLoginSupport;
import com.chaos.authorization.core.ChaosAuthorizationUserService;
import com.chaos.authorization.grant.ChaosAuthorizationGrantTypes;
import com.chaos.authorization.grant.ChaosGrantAuthenticationHandler;
import com.chaos.authorization.password.LoginFailureLimiter;
import com.chaos.security.api.auth.LoginUser;
import java.util.Map;
import org.springframework.security.oauth2.core.AuthorizationGrantType;

/**
 * 邮箱验证码 {@code grant_type=email_code} 认证处理器。
 *
 * <p>请求参数：{@code email}、{@code code}，可选 {@code tenant_id} / {@code tenant_code}。核验通过后调用
 * {@link ChaosAuthorizationUserService#loadByEmail(String, String)} 加载用户；失败锁定与错误映射与 {@code sms_code} 一致。</p>
 *
 * @author Michael
 * @since 4.3.0
 */
public class EmailCodeGrantAuthenticationHandler implements ChaosGrantAuthenticationHandler {

    private static final String EMAIL = "email";

    private static final String CHANNEL = "email";

    private final ChaosAuthorizationUserService userService;

    private final EmailCodeVerifier emailCodeVerifier;

    private final VerificationCodeLoginSupport loginSupport;

    /**
     * 创建邮箱验证码登录处理器。
     *
     * @param userService 业务身份加载服务
     * @param emailCodeVerifier 邮箱验证码核验
     * @param loginFailureLimiter 登录失败锁定器，可为 {@code null}
     */
    public EmailCodeGrantAuthenticationHandler(
            ChaosAuthorizationUserService userService,
            EmailCodeVerifier emailCodeVerifier,
            LoginFailureLimiter loginFailureLimiter) {
        this.userService = userService;
        this.emailCodeVerifier = emailCodeVerifier;
        this.loginSupport = new VerificationCodeLoginSupport(loginFailureLimiter, CHANNEL);
    }

    @Override
    public AuthorizationGrantType grantType() {
        return ChaosAuthorizationGrantTypes.EMAIL_CODE;
    }

    @Override
    public LoginUser authenticate(Map<String, Object> parameters) {
        String email = VerificationCodeLoginSupport.required(parameters, EMAIL).trim();
        String code = VerificationCodeLoginSupport.code(parameters);
        String tenant = VerificationCodeLoginSupport.optionalTenant(parameters);
        String normalizedEmail = DefaultEmailCodeService.normalizeEmail(email);
        String lockTarget = normalizedEmail.isEmpty() ? email : normalizedEmail;
        return loginSupport.authenticate(
                tenant,
                lockTarget,
                () -> emailCodeVerifier.verify(tenant, email, code),
                () -> userService.loadByEmail(tenant, lockTarget),
                "email user is unavailable");
    }
}
