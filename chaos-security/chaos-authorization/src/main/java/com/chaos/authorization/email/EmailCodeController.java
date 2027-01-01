package com.chaos.authorization.email;

import com.chaos.authorization.code.SendCodeClientAuthenticator;
import com.chaos.authorization.code.SendCodeResponses;
import com.chaos.authorization.grant.ChaosAuthorizationGrantTypes;
import com.chaos.authorization.ratelimit.ServletClientIps;
import com.chaos.core.net.ForwardedClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 邮箱验证码发送端点，与 email_code 登录一起默认注册（{@code chaos.authorization.grant.default-email-enabled=false} 时不注册）。
 *
 * <p>调用方必须像令牌端点一样认证客户端（HTTP Basic 或表单参数 {@code client_id} / {@code client_secret}），
 * 且客户端声明了 {@code email_code} 授权类型；发码按该客户端的配置执行（图形验证码要求、发件人、邮件模板）。
 * 业务系统后端代用户调用时，用 {@code user_ip} 参数传入终端用户 IP，按 IP 的配额才按用户计算。</p>
 *
 * <p>成功返回 {@code {"sent":true,"expiresIn":秒}}；失败返回 {@code {"sent":false,"error":...}}，错误为
 * {@code invalid_client}（401）、{@code unauthorized_client}（403）、{@code invalid_email}、{@code invalid_captcha}（400）
 * 或 {@code rate_limited}（429）。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@RestController
public class EmailCodeController {

    private final DefaultEmailCodeService emailCodeService;

    private final ForwardedClientIpResolver clientIpResolver;

    private final SendCodeClientAuthenticator clientAuthenticator;

    private EmailCodeSendPolicy policy = (clientId, tenant) -> true;

    @Autowired(required = false)
    public void setSendPolicy(EmailCodeSendPolicy policy) {
        this.policy = Objects.requireNonNull(policy);
    }

    /**
     * 创建邮箱验证码发送控制器。
     *
     * @param emailCodeService 邮箱验证码服务
     * @param clientIpResolver 客户端 IP 解析器，用于按 IP 的发码配额
     * @param clientAuthenticator 发码客户端认证器
     */
    public EmailCodeController(
            DefaultEmailCodeService emailCodeService,
            ForwardedClientIpResolver clientIpResolver,
            SendCodeClientAuthenticator clientAuthenticator) {
        this.emailCodeService = Objects.requireNonNull(emailCodeService, "emailCodeService must not be null");
        this.clientIpResolver = Objects.requireNonNull(clientIpResolver, "clientIpResolver must not be null");
        this.clientAuthenticator = Objects.requireNonNull(clientAuthenticator, "clientAuthenticator must not be null");
    }

    /**
     * 发送一次性登录邮箱验证码。
     *
     * @param email 邮箱
     * @param tenantId 租户 ID，与 {@code tenant_code} 二选一
     * @param tenantCode 租户编码
     * @param captchaId 图形验证码 ID
     * @param captchaCode 图形验证码答案
     * @param userIp 终端用户 IP（由业务系统后端传入），用于按 IP 的配额
     * @param request 当前请求，用于客户端认证与解析请求 IP
     * @return 发送结果
     */
    @PostMapping("${chaos.authorization.email.send-path:/api/v1/auth/email/send}")
    public ResponseEntity<Map<String, Object>> send(
            @RequestParam(value = "email", required = false) String email,
            @RequestParam(value = "tenant_id", required = false) String tenantId,
            @RequestParam(value = "tenant_code", required = false) String tenantCode,
            @RequestParam(value = "captcha_id", required = false) String captchaId,
            @RequestParam(value = "captcha_code", required = false) String captchaCode,
            @RequestParam(value = "user_ip", required = false) String userIp,
            HttpServletRequest request) {
        SendCodeClientAuthenticator.Result client =
                clientAuthenticator.authenticate(request, ChaosAuthorizationGrantTypes.EMAIL_CODE);
        if (client.status() != SendCodeClientAuthenticator.Status.AUTHENTICATED) {
            return SendCodeResponses.clientRejected(client.status());
        }
        String tenant = SendCodeResponses.tenant(tenantId, tenantCode);
        if (!policy.allowEmailCode(client.client().getClientId(), tenant)) {
            return SendCodeResponses.sent(emailCodeService.ttlSeconds());
        }
        String quotaIp = SendCodeResponses.quotaIp(true, userIp, ServletClientIps.resolve(clientIpResolver, request));
        DefaultEmailCodeService.SendResult result = emailCodeService.sendCode(
                tenant, email, captchaId, captchaCode, quotaIp, client.client());
        return switch (result) {
            case SENT -> SendCodeResponses.sent(emailCodeService.ttlSeconds());
            case INVALID_EMAIL -> SendCodeResponses.badRequest("invalid_email");
            case INVALID_CAPTCHA -> SendCodeResponses.badRequest("invalid_captcha");
            case RATE_LIMITED -> SendCodeResponses.rateLimited();
        };
    }
}
