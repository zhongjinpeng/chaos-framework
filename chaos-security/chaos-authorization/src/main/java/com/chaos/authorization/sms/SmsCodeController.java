package com.chaos.authorization.sms;

import com.chaos.authorization.code.SendCodeClientAuthenticator;
import com.chaos.authorization.code.SendCodeResponses;
import com.chaos.authorization.grant.ChaosAuthorizationGrantTypes;
import com.chaos.authorization.ratelimit.ServletClientIps;
import com.chaos.core.net.ForwardedClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 可选的短信验证码发送端点（默认关闭，由 {@code chaos.authorization.sms.send-endpoint-enabled=true} 显式开启）。
 *
 * <p>4.3.0 起支持客户端认证（HTTP Basic 或表单参数 {@code client_id} / {@code client_secret}）：带了客户端凭据时，
 * 凭据必须有效且客户端声明了 {@code sms_code}，发码按该客户端的配置执行，客户端 ID 传给 {@link SmsSender}，
 * 并可用 {@code user_ip} 传入终端用户 IP。不带凭据的匿名请求只在 {@code chaos.authorization.sms.allow-anonymous-send=true}
 * （默认，兼容旧版本）时接受。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@RestController
public class SmsCodeController {

    private final DefaultSmsCodeService smsCodeService;

    private final ForwardedClientIpResolver clientIpResolver;

    private final SendCodeClientAuthenticator clientAuthenticator;

    private final boolean allowAnonymousSend;

    /**
     * 创建只接受匿名请求的短信验证码发送控制器（4.3.0 之前的行为）。
     *
     * @param smsCodeService 短信验证码服务
     */
    public SmsCodeController(DefaultSmsCodeService smsCodeService) {
        this(smsCodeService, new ForwardedClientIpResolver());
    }

    /**
     * 创建只接受匿名请求、按可信代理解析客户端 IP 的短信验证码发送控制器（4.3.0 之前的行为）。
     *
     * @param smsCodeService 短信验证码服务
     * @param clientIpResolver 客户端 IP 解析器，用于按 IP 的发码配额
     */
    public SmsCodeController(DefaultSmsCodeService smsCodeService, ForwardedClientIpResolver clientIpResolver) {
        this(smsCodeService, clientIpResolver, null, true);
    }

    /**
     * 创建支持客户端认证的短信验证码发送控制器。
     *
     * @param smsCodeService 短信验证码服务
     * @param clientIpResolver 客户端 IP 解析器，用于按 IP 的发码配额
     * @param clientAuthenticator 发码客户端认证器，为 {@code null} 时只接受匿名请求
     * @param allowAnonymousSend 是否接受不带客户端凭据的请求
     * @since 4.3.0
     */
    public SmsCodeController(
            DefaultSmsCodeService smsCodeService,
            ForwardedClientIpResolver clientIpResolver,
            SendCodeClientAuthenticator clientAuthenticator,
            boolean allowAnonymousSend) {
        this.smsCodeService = Objects.requireNonNull(smsCodeService, "smsCodeService must not be null");
        this.clientIpResolver = Objects.requireNonNull(clientIpResolver, "clientIpResolver must not be null");
        if (clientAuthenticator == null && !allowAnonymousSend) {
            throw new IllegalArgumentException("clientAuthenticator is required when anonymous send is not allowed");
        }
        this.clientAuthenticator = clientAuthenticator;
        this.allowAnonymousSend = allowAnonymousSend;
    }

    /**
     * 发送一次性登录短信验证码（不带请求上下文的编程式调用，按匿名请求处理并跳过按 IP 的配额）。
     *
     * @param mobile 手机号
     * @param tenantId 租户 ID
     * @param tenantCode 租户编码
     * @param captchaId 图形验证码 ID
     * @param captchaCode 图形验证码答案
     * @return 发送结果
     */
    public ResponseEntity<Map<String, Object>> send(
            String mobile,
            String tenantId,
            String tenantCode,
            String captchaId,
            String captchaCode) {
        return send(mobile, tenantId, tenantCode, captchaId, captchaCode, null);
    }

    /**
     * 发送一次性登录短信验证码（匿名，兼容旧签名）。
     *
     * @param mobile 手机号
     * @param tenantId 租户 ID
     * @param tenantCode 租户编码
     * @param captchaId 图形验证码 ID
     * @param captchaCode 图形验证码答案
     * @param request 当前请求，可为 {@code null}
     * @return 发送结果
     */
    public ResponseEntity<Map<String, Object>> send(
            String mobile,
            String tenantId,
            String tenantCode,
            String captchaId,
            String captchaCode,
            HttpServletRequest request) {
        return send(mobile, tenantId, tenantCode, captchaId, captchaCode, null, request);
    }

    /**
     * 发送一次性登录短信验证码。
     *
     * @param mobile 手机号
     * @param tenantId 租户 ID
     * @param tenantCode 租户编码
     * @param captchaId 图形验证码 ID
     * @param captchaCode 图形验证码答案
     * @param userIp 终端用户 IP（已认证客户端代用户调用时传入），用于按 IP 的配额
     * @param request 当前请求，用于客户端认证与解析请求 IP
     * @return 发送结果
     * @since 4.3.0
     */
    @PostMapping("${chaos.authorization.sms.send-path:/api/v1/auth/sms/send}")
    public ResponseEntity<Map<String, Object>> send(
            @RequestParam(value = "mobile", required = false) String mobile,
            @RequestParam(value = "tenant_id", required = false) String tenantId,
            @RequestParam(value = "tenant_code", required = false) String tenantCode,
            @RequestParam(value = "captcha_id", required = false) String captchaId,
            @RequestParam(value = "captcha_code", required = false) String captchaCode,
            @RequestParam(value = "user_ip", required = false) String userIp,
            HttpServletRequest request) {
        RegisteredClient client = null;
        if (request != null && clientAuthenticator != null) {
            SendCodeClientAuthenticator.Result result =
                    clientAuthenticator.authenticate(request, ChaosAuthorizationGrantTypes.SMS_CODE);
            if (result.status() == SendCodeClientAuthenticator.Status.AUTHENTICATED) {
                client = result.client();
            } else if (result.status() != SendCodeClientAuthenticator.Status.ANONYMOUS || !allowAnonymousSend) {
                return SendCodeResponses.clientRejected(result.status());
            }
        } else if (!allowAnonymousSend) {
            return SendCodeResponses.clientRejected(SendCodeClientAuthenticator.Status.ANONYMOUS);
        }
        String quotaIp = SendCodeResponses.quotaIp(
                client != null, userIp, request == null ? null : ServletClientIps.resolve(clientIpResolver, request));
        DefaultSmsCodeService.SendResult sendResult = smsCodeService.sendCode(
                SendCodeResponses.tenant(tenantId, tenantCode), mobile, captchaId, captchaCode, quotaIp, client);
        return switch (sendResult) {
            case SENT -> SendCodeResponses.sent(smsCodeService.ttlSeconds());
            case INVALID_MOBILE -> SendCodeResponses.badRequest("invalid_mobile");
            case INVALID_CAPTCHA -> SendCodeResponses.badRequest("invalid_captcha");
            case RATE_LIMITED -> SendCodeResponses.rateLimited();
        };
    }
}
