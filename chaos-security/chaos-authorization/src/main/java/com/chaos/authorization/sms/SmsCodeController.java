package com.chaos.authorization.sms;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 可选的短信验证码发送公开端点（默认关闭，由 {@code chaos.authorization.sms.send-endpoint-enabled=true} 显式开启）。
 *
 * @author Michael
 * @since 1.0.0
 */
@RestController
public class SmsCodeController {

    private final DefaultSmsCodeService smsCodeService;

    /**
     * 创建短信验证码发送控制器。
     *
     * @param smsCodeService 短信验证码服务
     */
    public SmsCodeController(DefaultSmsCodeService smsCodeService) {
        this.smsCodeService = Objects.requireNonNull(smsCodeService, "smsCodeService must not be null");
    }

    /**
     * 发送一次性登录短信验证码。
     */
    @PostMapping("${chaos.authorization.sms.send-path:/api/v1/auth/sms/send}")
    public ResponseEntity<Map<String, Object>> send(
            @RequestParam(value = "mobile", required = false) String mobile,
            @RequestParam(value = "tenant_id", required = false) String tenantId,
            @RequestParam(value = "tenant_code", required = false) String tenantCode,
            @RequestParam(value = "captcha_id", required = false) String captchaId,
            @RequestParam(value = "captcha_code", required = false) String captchaCode) {
        String tenant = (tenantId != null && !tenantId.isBlank())
                ? tenantId.trim()
                : (tenantCode == null ? "" : tenantCode.trim());
        DefaultSmsCodeService.SendResult sendResult =
                smsCodeService.sendCode(tenant, mobile, captchaId, captchaCode);
        Map<String, Object> body = new LinkedHashMap<>();
        return switch (sendResult) {
            case SENT -> {
                body.put("sent", true);
                body.put("expiresIn", smsCodeService.ttlSeconds());
                yield ResponseEntity.ok(body);
            }
            case INVALID_MOBILE -> {
                body.put("sent", false);
                body.put("error", "invalid_mobile");
                yield ResponseEntity.badRequest().body(body);
            }
            case INVALID_CAPTCHA -> {
                body.put("sent", false);
                body.put("error", "invalid_captcha");
                yield ResponseEntity.badRequest().body(body);
            }
            case RATE_LIMITED -> {
                body.put("sent", false);
                body.put("error", "rate_limited");
                yield ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(body);
            }
        };
    }
}
