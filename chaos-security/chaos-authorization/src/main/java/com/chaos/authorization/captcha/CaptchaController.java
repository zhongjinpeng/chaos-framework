package com.chaos.authorization.captcha;

import com.chaos.authorization.ratelimit.AuthorizationRateLimiter;
import com.chaos.authorization.ratelimit.ServletClientIps;
import com.chaos.core.net.ForwardedClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 图形验证码公开挑战端点。
 *
 * @author Michael
 * @since 1.0.0
 */
@RestController
public class CaptchaController {

    private final CaptchaService captchaService;

    private final AuthorizationRateLimiter rateLimiter;

    private final ForwardedClientIpResolver clientIpResolver;

    public CaptchaController(CaptchaService captchaService) {
        this(captchaService, null, new ForwardedClientIpResolver());
    }

    /**
     * 创建带创建配额的图形验证码端点。
     *
     * @param captchaService 图形验证码服务
     * @param rateLimiter 认证端点配额守卫，可为 {@code null}（不限流）
     * @param clientIpResolver 客户端 IP 解析器
     */
    public CaptchaController(
            CaptchaService captchaService,
            AuthorizationRateLimiter rateLimiter,
            ForwardedClientIpResolver clientIpResolver) {
        this.captchaService = captchaService;
        this.rateLimiter = rateLimiter;
        this.clientIpResolver = clientIpResolver == null ? new ForwardedClientIpResolver() : clientIpResolver;
    }

    /**
     * 创建新的图形验证码（不带请求上下文的编程式调用，跳过按 IP 的配额）。
     */
    public ResponseEntity<CaptchaChallenge> create() {
        return create(null);
    }

    /**
     * 创建新的图形验证码。
     */
    @GetMapping("${chaos.authorization.captcha.path:/api/v1/auth/captcha}")
    public ResponseEntity<CaptchaChallenge> create(HttpServletRequest request) {
        if (rateLimiter != null
                && !rateLimiter.tryAcquireCaptcha(ServletClientIps.resolve(clientIpResolver, request))) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header("Retry-After", "60")
                    .cacheControl(CacheControl.noStore())
                    .build();
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(captchaService.create());
    }
}
