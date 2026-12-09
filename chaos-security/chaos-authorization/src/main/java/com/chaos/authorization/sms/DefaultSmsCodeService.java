package com.chaos.authorization.sms;

import com.chaos.authorization.captcha.CaptchaService;
import com.chaos.authorization.ratelimit.AuthorizationRateLimiter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Objects;

/**
 * 默认短信验证码生成、冷却防刷、哈希存储与一次性核验服务。
 *
 * @author Michael
 * @since 1.0.0
 */
public class DefaultSmsCodeService implements SmsCodeVerifier {

    private final SmsCodeStore store;

    private final SmsSender smsSender;

    private final CaptchaService captchaService;

    private final int codeLength;

    private final Duration ttl;

    private final Duration sendCooldown;

    private final boolean requireCaptcha;

    private final AuthorizationRateLimiter rateLimiter;

    /**
     * 发送冷却使用的固定作用域：与租户无关。
     */
    private static final String COOLDOWN_SCOPE = "";

    private final SecureRandom secureRandom = new SecureRandom();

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
        this.rateLimiter = rateLimiter;
        this.store = Objects.requireNonNull(store, "store must not be null");
        this.smsSender = smsSender;
        this.captchaService = captchaService;
        this.codeLength = Math.max(4, codeLength);
        this.ttl = (ttl == null || ttl.isZero() || ttl.isNegative()) ? Duration.ofMinutes(5) : ttl;
        this.sendCooldown = sendCooldown == null ? Duration.ZERO : sendCooldown;
        this.requireCaptcha = requireCaptcha;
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
        if (requireCaptcha) {
            if (captchaService == null
                    || captchaId == null || captchaId.isBlank()
                    || captchaCode == null || captchaCode.isBlank()
                    || !captchaService.verify(captchaId, captchaCode)) {
                return SendResult.INVALID_CAPTCHA;
            }
        }
        String normalizedTenant = normalizeTenant(tenant);
        // 冷却只按手机号计：tenant_id 由客户端随意填写，按租户分桶会让攻击者换租户无限次轰炸同一号码。
        if (!store.tryAcquireSendCooldown(COOLDOWN_SCOPE, normalizedMobile, sendCooldown)) {
            return SendResult.RATE_LIMITED;
        }
        if (rateLimiter != null && !rateLimiter.tryAcquireSmsSendByMobileAndGlobal(normalizedMobile)) {
            // 被配额拒绝的请求没有发码，释放刚占用的冷却，配额恢复后可立即重试
            store.releaseSendCooldown(COOLDOWN_SCOPE, normalizedMobile);
            return SendResult.RATE_LIMITED;
        }
        String code = generateNumericCode(codeLength);
        store.save(normalizedTenant, normalizedMobile, digest(normalizedTenant, normalizedMobile, code), ttl);
        try {
            smsSender.send(normalizedTenant, mobile.trim(), code, ttl);
        } catch (RuntimeException ex) {
            // 网关发送失败时用户没有收到验证码，释放冷却让用户可以立即重试；配额已扣减，仍能挡住借失败刷接口
            try {
                store.releaseSendCooldown(COOLDOWN_SCOPE, normalizedMobile);
            } catch (RuntimeException releaseEx) {
                ex.addSuppressed(releaseEx);
            }
            throw ex;
        }
        return SendResult.SENT;
    }

    /**
     * 供编程式自定义发码场景直接写入验证码（不触发 {@link SmsSender}）。
     */
    public void storeCode(String tenant, String mobile, String code) {
        if (mobile == null || mobile.isBlank() || code == null || code.isBlank()) {
            throw new IllegalArgumentException("mobile and code must not be blank");
        }
        String normalizedTenant = normalizeTenant(tenant);
        String normalizedMobile = normalizeMobile(mobile);
        store.save(normalizedTenant, normalizedMobile, digest(normalizedTenant, normalizedMobile, code.trim()), ttl);
    }

    @Override
    public boolean verify(String mobile, String code) {
        return verify("", mobile, code);
    }

    @Override
    public boolean verify(String tenant, String mobile, String code) {
        if (mobile == null || mobile.isBlank() || code == null || code.isBlank()) {
            return false;
        }
        String normalizedTenant = normalizeTenant(tenant);
        String normalizedMobile = normalizeMobile(mobile);
        if (normalizedMobile.isEmpty()) {
            return false;
        }
        return store.consume(
                normalizedTenant,
                normalizedMobile,
                digest(normalizedTenant, normalizedMobile, code.trim())
        );
    }

    /**
     * 返回配置的验证码有效期（秒）。
     */
    public long ttlSeconds() {
        return ttl.toSeconds();
    }

    private String generateNumericCode(int length) {
        StringBuilder builder = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            builder.append(secureRandom.nextInt(10));
        }
        return builder.toString();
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

    private static String normalizeTenant(String tenant) {
        return tenant == null ? "" : tenant.trim();
    }

    static String digest(String tenant, String mobile, String code) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String payload = tenant + ":" + mobile + ":" + code;
            return HexFormat.of().formatHex(digest.digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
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
