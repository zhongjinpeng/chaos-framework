package com.chaos.authorization.sms;

import com.chaos.authorization.captcha.CaptchaService;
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
        if (mobile == null || mobile.isBlank()) {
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
        String normalizedMobile = mobile.trim();
        if (!store.tryAcquireSendCooldown(normalizedTenant, normalizedMobile, sendCooldown)) {
            return SendResult.RATE_LIMITED;
        }
        String code = generateNumericCode(codeLength);
        store.save(normalizedTenant, normalizedMobile, digest(normalizedTenant, normalizedMobile, code), ttl);
        smsSender.send(normalizedTenant, normalizedMobile, code, ttl);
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
        String normalizedMobile = mobile.trim();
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
        String normalizedMobile = mobile.trim();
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
         * 处于发送冷却窗口内，拒绝重复下发。
         */
        RATE_LIMITED
    }
}
