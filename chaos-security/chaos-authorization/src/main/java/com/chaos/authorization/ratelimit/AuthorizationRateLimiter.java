package com.chaos.authorization.ratelimit;

import com.chaos.authorization.core.ChaosAuthorizationProperties;
import com.chaos.core.ratelimit.RateLimitContext;
import com.chaos.core.ratelimit.RateLimiter;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 认证端点配额守卫：短信发码、password / sms_code 登录、图形验证码创建。
 *
 * <p>计数委托给 chaos-core {@link RateLimiter} 端口（容器中的 Redisson 集群限流、授权服务器基于
 * StringRedisTemplate 的 Redis 限流，或开发环境的内存限流），每个维度使用独立 key 与统计窗口：</p>
 * <ul>
 *     <li>按客户端 IP：抵御单一来源刷接口（IP 由可信代理解析，不信任客户端自报）；</li>
 *     <li>按手机号：防止对同一号码短信轰炸；</li>
 *     <li>全局：兜底短信费用与下游容量。</li>
 * </ul>
 * <p>限流后端异常时按 {@code chaos.authorization.rate-limit.fail-open} 放行（默认，记录告警）或拒绝。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class AuthorizationRateLimiter {

    /**
     * 超出配额时 OAuth2 错误响应使用的扩展错误码，token 端点据此返回 HTTP 429。
     */
    public static final String RATE_LIMITED_ERROR = "rate_limited";

    private static final Logger LOGGER = LoggerFactory.getLogger(AuthorizationRateLimiter.class);

    private final RateLimiter rateLimiter;

    private final ChaosAuthorizationProperties.RateLimit config;

    private final Set<String> loginGrantTypes;

    /**
     * 创建认证端点配额守卫。
     *
     * @param rateLimiter 限流端口
     * @param config 配额配置
     */
    public AuthorizationRateLimiter(RateLimiter rateLimiter, ChaosAuthorizationProperties.RateLimit config) {
        this.rateLimiter = Objects.requireNonNull(rateLimiter, "rateLimiter must not be null");
        this.config = Objects.requireNonNull(config, "config must not be null");
        this.loginGrantTypes = config.getLogin().getGrantTypes().stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * 底层限流端口，供生产安全检查识别内存实现。
     */
    public RateLimiter rateLimiter() {
        return rateLimiter;
    }

    /**
     * 短信发码：按客户端 IP 占用配额。
     *
     * @param clientIp 客户端 IP，为空时跳过该维度
     * @return 未超限时返回 {@code true}
     */
    public boolean tryAcquireSmsSendByIp(String clientIp) {
        return acquire("sms-send:ip:", clientIp, config.getSmsSend().getPerIp());
    }

    /**
     * 短信发码：按手机号与全局占用配额（在图形验证码与重发冷却通过后、实际发送前调用）。
     *
     * @param normalizedMobile 规范化后的手机号
     * @return 未超限时返回 {@code true}
     */
    public boolean tryAcquireSmsSendByMobileAndGlobal(String normalizedMobile) {
        ChaosAuthorizationProperties.SmsSendRateLimit smsSend = config.getSmsSend();
        return acquire("sms-send:mobile:", normalizedMobile, smsSend.getPerMobile())
                && acquire("sms-send:global", "", smsSend.getGlobal());
    }

    /**
     * 邮箱发码：按客户端 IP 占用配额。
     *
     * @param clientIp 客户端 IP，为空时跳过该维度
     * @return 未超限时返回 {@code true}
     * @since 4.3.0
     */
    public boolean tryAcquireEmailSendByIp(String clientIp) {
        return acquire("email-send:ip:", clientIp, config.getEmailSend().getPerIp());
    }

    /**
     * 邮箱发码：按邮箱与全局占用配额（在图形验证码与重发冷却通过后、实际发送前调用）。
     *
     * @param normalizedEmail 规范化后的邮箱
     * @return 未超限时返回 {@code true}
     * @since 4.3.0
     */
    public boolean tryAcquireEmailSendByAddressAndGlobal(String normalizedEmail) {
        ChaosAuthorizationProperties.EmailSendRateLimit emailSend = config.getEmailSend();
        return acquire("email-send:email:", normalizedEmail, emailSend.getPerEmail())
                && acquire("email-send:global", "", emailSend.getGlobal());
    }

    /**
     * 登录：对配置的 grant_type 按客户端 IP 与全局占用配额。
     *
     * @param grantType grant_type
     * @param clientIp 客户端 IP，为空时跳过 IP 维度
     * @return 未超限或该 grant_type 不受约束时返回 {@code true}
     */
    public boolean tryAcquireLogin(String grantType, String clientIp) {
        if (grantType == null || !loginGrantTypes.contains(grantType)) {
            return true;
        }
        ChaosAuthorizationProperties.LoginRateLimit login = config.getLogin();
        return acquire("login:ip:", clientIp, login.getPerIp())
                && acquire("login:global", "", login.getGlobal());
    }

    /**
     * 图形验证码创建：按客户端 IP 与全局占用配额。
     *
     * @param clientIp 客户端 IP，为空时跳过 IP 维度
     * @return 未超限时返回 {@code true}
     */
    public boolean tryAcquireCaptcha(String clientIp) {
        ChaosAuthorizationProperties.CaptchaRateLimit captcha = config.getCaptcha();
        return acquire("captcha:ip:", clientIp, captcha.getPerIp())
                && acquire("captcha:global", "", captcha.getGlobal());
    }

    private boolean acquire(String dimension, String subject, RateQuota quota) {
        if (!config.isEnabled() || quota == null || !quota.isActive() || subject == null) {
            return true;
        }
        boolean global = subject.isEmpty() && dimension.endsWith("global");
        if (!global && subject.isBlank()) {
            return true;
        }
        String key = "chaos-authorization:" + dimension + subject.trim().toLowerCase(Locale.ROOT);
        try {
            boolean allowed = rateLimiter.tryAcquire(
                    RateLimitContext.perWindow(key, quota.getLimit(), quota.getWindow()));
            if (!allowed) {
                LOGGER.warn("认证端点配额已用尽: dimension={}, limit={}/{}", dimension, quota.getLimit(), quota.getWindow());
            }
            return allowed;
        } catch (RuntimeException ex) {
            if (config.isFailOpen()) {
                LOGGER.warn("认证端点限流后端不可用，按 fail-open 放行: dimension={}, error={}", dimension, ex.toString());
                return true;
            }
            LOGGER.error("认证端点限流后端不可用，按 fail-closed 拒绝: dimension={}", dimension, ex);
            return false;
        }
    }
}
