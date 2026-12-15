package com.chaos.authorization.code;

import com.chaos.authorization.captcha.CaptchaService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * 与渠道无关的一次性验证码签发与核验：图形验证码挑战、重发冷却、配额、随机生成、摘要存储与一次性消费。
 *
 * <p>短信、邮件等渠道的服务只负责地址规范化、按 IP 的配额和实际投递，其余规则都在这里，保证各渠道防刷行为一致。
 * 存储只保存 {@code SHA-256(tenant:target:code)} 摘要，不保存明文验证码。</p>
 *
 * @author Michael
 * @since 4.3.0
 */
public final class VerificationCodeIssuer {

    /** 验证码最少位数。 */
    private static final int MIN_CODE_LENGTH = 4;

    /** 未配置有效期时的默认值。 */
    private static final Duration DEFAULT_TTL = Duration.ofMinutes(5);

    /** 发送冷却使用的固定作用域：与租户无关，避免攻击者更换租户参数绕过冷却。 */
    private static final String COOLDOWN_SCOPE = "";

    private final VerificationCodeStore store;

    private final CaptchaService captchaService;

    private final int codeLength;

    private final Duration ttl;

    private final Duration sendCooldown;

    private final boolean requireCaptcha;

    private final SecureRandom secureRandom = new SecureRandom();

    /**
     * 创建验证码签发器。
     *
     * @param store 验证码存储
     * @param captchaService 图形验证码服务，可为 {@code null}
     * @param codeLength 数字验证码长度（最少 4 位）
     * @param ttl 验证码有效期，非正数时取 5 分钟
     * @param sendCooldown 重发冷却时长，为 {@code null} 时不冷却
     * @param requireCaptcha 发码前是否要求通过图形验证码
     */
    public VerificationCodeIssuer(
            VerificationCodeStore store,
            CaptchaService captchaService,
            int codeLength,
            Duration ttl,
            Duration sendCooldown,
            boolean requireCaptcha) {
        this.store = Objects.requireNonNull(store, "store must not be null");
        this.captchaService = captchaService;
        this.codeLength = Math.max(MIN_CODE_LENGTH, codeLength);
        this.ttl = (ttl == null || ttl.isZero() || ttl.isNegative()) ? DEFAULT_TTL : ttl;
        this.sendCooldown = sendCooldown == null ? Duration.ZERO : sendCooldown;
        this.requireCaptcha = requireCaptcha;
    }

    /**
     * 生成并投递一次性验证码。
     *
     * <p>检查顺序：图形验证码 → 重发冷却 → 地址与全局配额 → 保存摘要 → 投递。配额放在图形验证码之后，
     * 未通过人机校验的请求无法耗尽他人地址或全站的配额；放在冷却之后，冷却期内的重复请求不消耗配额。
     * 配额拒绝或投递失败时释放刚占用的冷却，用户可以立即重试；投递失败时异常原样抛出。</p>
     *
     * @param tenant 租户标识，可为空
     * @param target 渠道内规范化后的接收地址，不能为空
     * @param captchaId 图形验证码 ID
     * @param captchaCode 图形验证码答案
     * @param targetQuota 地址与全局配额检查，可为 {@code null}（不检查）
     * @param delivery 实际投递动作
     * @return 签发结果
     */
    public IssueResult issue(
            String tenant,
            String target,
            String captchaId,
            String captchaCode,
            Predicate<String> targetQuota,
            CodeDelivery delivery) {
        return issue(tenant, target, captchaId, captchaCode, requireCaptcha, targetQuota, delivery);
    }

    /**
     * 生成并投递一次性验证码，图形验证码要求由调用方决定（例如按发码客户端的配置）。
     *
     * @param tenant 租户标识，可为空
     * @param target 渠道内规范化后的接收地址，不能为空
     * @param captchaId 图形验证码 ID
     * @param captchaCode 图形验证码答案
     * @param captchaRequired 本次发码是否要求通过图形验证码
     * @param targetQuota 地址与全局配额检查，可为 {@code null}（不检查）
     * @param delivery 实际投递动作
     * @return 签发结果
     */
    public IssueResult issue(
            String tenant,
            String target,
            String captchaId,
            String captchaCode,
            boolean captchaRequired,
            Predicate<String> targetQuota,
            CodeDelivery delivery) {
        Objects.requireNonNull(delivery, "delivery must not be null");
        if (captchaRequired && !captchaPassed(captchaId, captchaCode)) {
            return IssueResult.INVALID_CAPTCHA;
        }
        if (!store.tryAcquireSendCooldown(COOLDOWN_SCOPE, target, sendCooldown)) {
            return IssueResult.RATE_LIMITED;
        }
        if (targetQuota != null && !targetQuota.test(target)) {
            store.releaseSendCooldown(COOLDOWN_SCOPE, target);
            return IssueResult.RATE_LIMITED;
        }
        String normalizedTenant = normalizeTenant(tenant);
        String code = generateNumericCode();
        store.save(normalizedTenant, target, digest(normalizedTenant, target, code), ttl);
        try {
            delivery.deliver(normalizedTenant, code, ttl);
        } catch (RuntimeException ex) {
            try {
                store.releaseSendCooldown(COOLDOWN_SCOPE, target);
            } catch (RuntimeException releaseEx) {
                ex.addSuppressed(releaseEx);
            }
            throw ex;
        }
        return IssueResult.ISSUED;
    }

    /**
     * 直接写入指定验证码（不投递），供编程式自定义发码场景使用。
     *
     * @param tenant 租户标识，可为空
     * @param target 规范化后的接收地址
     * @param code 明文验证码
     */
    public void store(String tenant, String target, String code) {
        if (target == null || target.isBlank() || code == null || code.isBlank()) {
            throw new IllegalArgumentException("target and code must not be blank");
        }
        String normalizedTenant = normalizeTenant(tenant);
        store.save(normalizedTenant, target, digest(normalizedTenant, target, code.trim()), ttl);
    }

    /**
     * 核验并一次性消费验证码。
     *
     * @param tenant 租户标识，可为空
     * @param target 规范化后的接收地址
     * @param code 用户输入的验证码
     * @return 匹配且未过期时返回 {@code true}
     */
    public boolean verify(String tenant, String target, String code) {
        if (target == null || target.isBlank() || code == null || code.isBlank()) {
            return false;
        }
        String normalizedTenant = normalizeTenant(tenant);
        return store.consume(normalizedTenant, target, digest(normalizedTenant, target, code.trim()));
    }

    /**
     * 默认是否要求图形验证码（构造时传入的全局配置）。
     *
     * @return 要求时返回 {@code true}
     */
    public boolean requireCaptcha() {
        return requireCaptcha;
    }

    /**
     * 验证码有效期。
     *
     * @return 有效期
     */
    public Duration ttl() {
        return ttl;
    }

    /**
     * 计算存储使用的验证码摘要。
     *
     * @param tenant 规范化后的租户
     * @param target 规范化后的接收地址
     * @param code 明文验证码
     * @return 十六进制 SHA-256 摘要
     */
    public static String digest(String tenant, String target, String code) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String payload = tenant + ":" + target + ":" + code;
            return HexFormat.of().formatHex(digest.digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    private boolean captchaPassed(String captchaId, String captchaCode) {
        return captchaService != null
                && captchaId != null && !captchaId.isBlank()
                && captchaCode != null && !captchaCode.isBlank()
                && captchaService.verify(captchaId, captchaCode);
    }

    private String generateNumericCode() {
        StringBuilder builder = new StringBuilder(codeLength);
        for (int i = 0; i < codeLength; i++) {
            builder.append(secureRandom.nextInt(10));
        }
        return builder.toString();
    }

    private static String normalizeTenant(String tenant) {
        return tenant == null ? "" : tenant.trim();
    }

    /**
     * 验证码投递动作，由渠道服务提供（调用短信网关或发送邮件）。
     */
    @FunctionalInterface
    public interface CodeDelivery {

        /**
         * 投递明文验证码。
         *
         * @param tenant 规范化后的租户
         * @param code 明文验证码
         * @param ttl 有效期
         */
        void deliver(String tenant, String code, Duration ttl);
    }

    /**
     * 签发结果。
     */
    public enum IssueResult {
        /**
         * 已生成并投递。
         */
        ISSUED,
        /**
         * 图形验证码缺失或校验未通过。
         */
        INVALID_CAPTCHA,
        /**
         * 处于发送冷却窗口内，或超出地址 / 全局配额。
         */
        RATE_LIMITED
    }
}
