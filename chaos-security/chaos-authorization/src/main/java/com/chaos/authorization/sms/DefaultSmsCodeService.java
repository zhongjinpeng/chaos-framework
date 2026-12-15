package com.chaos.authorization.sms;

import com.chaos.authorization.captcha.CaptchaService;
import com.chaos.authorization.code.ClientCodeSettings;
import com.chaos.authorization.code.VerificationCodeIssuer;
import com.chaos.authorization.ratelimit.AuthorizationRateLimiter;
import java.time.Duration;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

/**
 * 默认短信验证码生成、冷却防刷、哈希存储与一次性核验服务。
 *
 * <p>与渠道无关的规则（图形验证码、冷却、配额顺序、摘要存储、一次性消费）由 {@link VerificationCodeIssuer} 实现，
 * 本类负责手机号规范化、按 IP 的配额与调用 {@link SmsSender}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class DefaultSmsCodeService implements SmsCodeVerifier {

    private final VerificationCodeIssuer issuer;

    private final SmsSender smsSender;

    private final AuthorizationRateLimiter rateLimiter;

    /**
     * 创建短信验证码服务。
     *
     * @param store 验证码存储（内存或 Redis）
     * @param smsSender 短信发送网关，仅核验不通过本服务发码时可为 {@code null}
     * @param captchaService 可选图形验证码服务
     * @param codeLength 数字验证码长度（最少 4 位）
     * @param ttl 验证码有效期
     * @param sendCooldown 重发冷却时长
     * @param requireCaptcha 发码前是否要求校验图形验证码
     */
    public DefaultSmsCodeService(
            SmsCodeStore store,
            SmsSender smsSender,
            CaptchaService captchaService,
            int codeLength,
            Duration ttl,
            Duration sendCooldown,
            boolean requireCaptcha) {
        this(store, smsSender, captchaService, codeLength, ttl, sendCooldown, requireCaptcha, null);
    }

    /**
     * 创建带发码配额的短信验证码服务。
     *
     * @param store 验证码存储（内存或 Redis）
     * @param smsSender 短信发送网关，仅核验不通过本服务发码时可为 {@code null}
     * @param captchaService 可选图形验证码服务
     * @param codeLength 数字验证码长度（最少 4 位）
     * @param ttl 验证码有效期
     * @param sendCooldown 重发冷却时长
     * @param requireCaptcha 发码前是否要求校验图形验证码
     * @param rateLimiter 认证端点配额守卫，可为 {@code null}（只有重发冷却）
     */
    public DefaultSmsCodeService(
            SmsCodeStore store,
            SmsSender smsSender,
            CaptchaService captchaService,
            int codeLength,
            Duration ttl,
            Duration sendCooldown,
            boolean requireCaptcha,
            AuthorizationRateLimiter rateLimiter) {
        this.issuer = new VerificationCodeIssuer(store, captchaService, codeLength, ttl, sendCooldown, requireCaptcha);
        this.smsSender = smsSender;
        this.rateLimiter = rateLimiter;
    }

    /**
     * 生成并发送一次性短信验证码。
     *
     * @param tenant 租户标识，可为空字符串
     * @param mobile 手机号
     * @param captchaId 图形验证码 ID（当 {@code requireCaptcha=true} 时必填）
     * @param captchaCode 图形验证码答案
     * @return 发送结果状态
     */
    public SendResult sendCode(String tenant, String mobile, String captchaId, String captchaCode) {
        return sendCode(tenant, mobile, captchaId, captchaCode, null);
    }

    /**
     * 生成并发送一次性短信验证码，并按客户端 IP、手机号与全局维度检查发码配额。
     *
     * <p>检查顺序：客户端 IP 配额 → 手机号格式 → 图形验证码 → 重发冷却 → 手机号与全局配额 → 发送。
     * 手机号与全局配额放在图形验证码之后，未通过人机校验的请求无法耗尽他人号码或全站的配额；
     * 放在冷却之后，冷却期内的重复请求不消耗配额；配额拒绝时释放刚占用的冷却，被拒绝的请求不会开始冷却。</p>
     *
     * @param tenant 租户标识，可为空字符串
     * @param mobile 手机号
     * @param captchaId 图形验证码 ID（当 {@code requireCaptcha=true} 时必填）
     * @param captchaCode 图形验证码答案
     * @param clientIp 按可信代理解析的客户端 IP，为空时跳过 IP 维度
     * @return 发送结果状态
     */
    public SendResult sendCode(String tenant, String mobile, String captchaId, String captchaCode, String clientIp) {
        return sendCode(tenant, mobile, captchaId, captchaCode, clientIp, null);
    }

    /**
     * 按发码客户端的配置生成并发送一次性短信验证码。
     *
     * <p>检查顺序同 {@link #sendCode(String, String, String, String, String)}；图形验证码要求优先使用客户端的
     * {@link ClientCodeSettings#SMS_REQUIRE_CAPTCHA}，客户端 ID 通过 {@link SmsCodeMessage} 传给 {@link SmsSender}。</p>
     *
     * @param tenant 租户标识，可为空字符串
     * @param mobile 手机号
     * @param captchaId 图形验证码 ID
     * @param captchaCode 图形验证码答案
     * @param clientIp 用户的客户端 IP，为空时跳过 IP 维度
     * @param client 已认证的发码客户端，可为 {@code null}（匿名，按全局配置）
     * @return 发送结果状态
     * @since 4.3.0
     */
    public SendResult sendCode(
            String tenant, String mobile, String captchaId, String captchaCode, String clientIp, RegisteredClient client) {
        if (rateLimiter != null && !rateLimiter.tryAcquireSmsSendByIp(clientIp)) {
            return SendResult.RATE_LIMITED;
        }
        String normalizedMobile = normalizeMobile(mobile);
        if (normalizedMobile.isEmpty()) {
            return SendResult.INVALID_MOBILE;
        }
        if (smsSender == null) {
            throw new IllegalStateException("SmsSender bean is required to send sms verification codes");
        }
        VerificationCodeIssuer.IssueResult result = issuer.issue(
                tenant,
                normalizedMobile,
                captchaId,
                captchaCode,
                ClientCodeSettings.bool(client, ClientCodeSettings.SMS_REQUIRE_CAPTCHA, issuer.requireCaptcha()),
                rateLimiter == null ? null : rateLimiter::tryAcquireSmsSendByMobileAndGlobal,
                (normalizedTenant, code, codeTtl) -> smsSender.send(new SmsCodeMessage(
                        normalizedTenant, client == null ? null : client.getClientId(), mobile.trim(), code, codeTtl)));
        return switch (result) {
            case ISSUED -> SendResult.SENT;
            case INVALID_CAPTCHA -> SendResult.INVALID_CAPTCHA;
            case RATE_LIMITED -> SendResult.RATE_LIMITED;
        };
    }

    /**
     * 供编程式自定义发码场景直接写入验证码（不触发 {@link SmsSender}）。
     */
    public void storeCode(String tenant, String mobile, String code) {
        if (mobile == null || mobile.isBlank() || code == null || code.isBlank()) {
            throw new IllegalArgumentException("mobile and code must not be blank");
        }
        issuer.store(tenant, normalizeMobile(mobile), code);
    }

    @Override
    public boolean verify(String mobile, String code) {
        return verify("", mobile, code);
    }

    @Override
    public boolean verify(String tenant, String mobile, String code) {
        if (mobile == null || mobile.isBlank()) {
            return false;
        }
        return issuer.verify(tenant, normalizeMobile(mobile), code);
    }

    /**
     * 返回配置的验证码有效期（秒）。
     */
    public long ttlSeconds() {
        return issuer.ttl().toSeconds();
    }

    /**
     * 只保留数字并去掉国际前缀 {@code 00}，使 {@code +86 138-0013-8000}、{@code 8613800138000}
     * 映射到同一个 key。不补国家码：{@code 13800138000} 与 {@code 8613800138000} 仍是两个号码。
     */
    static String normalizeMobile(String mobile) {
        if (mobile == null) {
            return "";
        }
        StringBuilder digits = new StringBuilder(mobile.length());
        for (int i = 0; i < mobile.length(); i++) {
            char ch = mobile.charAt(i);
            if (ch >= '0' && ch <= '9') {
                digits.append(ch);
            }
        }
        if (digits.length() > 2 && digits.charAt(0) == '0' && digits.charAt(1) == '0') {
            digits.delete(0, 2);
        }
        return digits.toString();
    }

    static String digest(String tenant, String mobile, String code) {
        return VerificationCodeIssuer.digest(tenant, mobile, code);
    }

    /**
     * 短信验证码发送结果枚举。
     */
    public enum SendResult {
        /**
         * 发送成功。
         */
        SENT,
        /**
         * 手机号为空或格式无效。
         */
        INVALID_MOBILE,
        /**
         * 图形验证码缺失或校验未通过。
         */
        INVALID_CAPTCHA,
        /**
         * 处于发送冷却窗口内，或超出客户端 IP / 手机号 / 全局发码配额，拒绝下发。
         */
        RATE_LIMITED
    }
}
