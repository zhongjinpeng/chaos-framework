package com.chaos.authorization.email;

import com.chaos.authorization.captcha.CaptchaService;
import com.chaos.authorization.code.ClientCodeSettings;
import com.chaos.authorization.code.VerificationCodeIssuer;
import com.chaos.authorization.ratelimit.AuthorizationRateLimiter;
import java.time.Duration;
import java.util.Locale;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

/**
 * 默认邮箱验证码服务：生成、冷却防刷、摘要存储与一次性核验。
 *
 * <p>与短信共用 {@link VerificationCodeIssuer} 的规则；本类负责邮箱规范化与格式校验、按 IP 的配额和调用
 * {@link EmailSender}。发码不查询邮箱是否已注册，未注册的邮箱同样返回成功，接口不会泄露账号是否存在。</p>
 *
 * @author Michael
 * @since 4.3.0
 */
public class DefaultEmailCodeService implements EmailCodeVerifier {

    /** RFC 5321 规定的邮箱地址最大长度。 */
    private static final int MAX_EMAIL_LENGTH = 254;

    /** RFC 5321 规定的本地部分最大长度。 */
    private static final int MAX_LOCAL_PART_LENGTH = 64;

    private final VerificationCodeIssuer issuer;

    private final EmailSender emailSender;

    private final AuthorizationRateLimiter rateLimiter;

    /**
     * 创建邮箱验证码服务。
     *
     * @param store 验证码存储
     * @param emailSender 邮件投递，仅核验不发码时可为 {@code null}
     * @param captchaService 图形验证码服务，可为 {@code null}
     * @param codeLength 数字验证码长度（最少 4 位）
     * @param ttl 验证码有效期
     * @param sendCooldown 同一邮箱的重发冷却
     * @param requireCaptcha 发码前是否要求通过图形验证码
     * @param rateLimiter 认证端点配额守卫，可为 {@code null}（只有重发冷却）
     */
    public DefaultEmailCodeService(
            EmailCodeStore store,
            EmailSender emailSender,
            CaptchaService captchaService,
            int codeLength,
            Duration ttl,
            Duration sendCooldown,
            boolean requireCaptcha,
            AuthorizationRateLimiter rateLimiter) {
        this.issuer = new VerificationCodeIssuer(store, captchaService, codeLength, ttl, sendCooldown, requireCaptcha);
        this.emailSender = emailSender;
        this.rateLimiter = rateLimiter;
    }

    /**
     * 不区分客户端地生成并发送一次性邮箱验证码（编程式自定义发码接口使用），按全局配置执行。
     *
     * @param tenant 租户标识，可为空
     * @param email 邮箱
     * @param captchaId 图形验证码 ID
     * @param captchaCode 图形验证码答案
     * @param clientIp 用户的客户端 IP，为空时跳过 IP 维度
     * @return 发送结果
     */
    public SendResult sendCode(String tenant, String email, String captchaId, String captchaCode, String clientIp) {
        return sendCode(tenant, email, captchaId, captchaCode, clientIp, null);
    }

    /**
     * 按发码客户端的配置生成并发送一次性邮箱验证码。
     *
     * <p>检查顺序：客户端 IP 配额 → 邮箱格式 → 图形验证码 → 重发冷却 → 邮箱与全局配额 → 发送。
     * 图形验证码要求、发件人与邮件模板优先使用客户端的 {@link ClientCodeSettings}，没有配置时使用全局配置。</p>
     *
     * @param tenant 租户标识，可为空
     * @param email 邮箱
     * @param captchaId 图形验证码 ID
     * @param captchaCode 图形验证码答案
     * @param clientIp 用户的客户端 IP，为空时跳过 IP 维度
     * @param client 已认证的发码客户端，可为 {@code null}（按全局配置）
     * @return 发送结果
     */
    public SendResult sendCode(
            String tenant, String email, String captchaId, String captchaCode, String clientIp, RegisteredClient client) {
        if (rateLimiter != null && !rateLimiter.tryAcquireEmailSendByIp(clientIp)) {
            return SendResult.RATE_LIMITED;
        }
        String normalizedEmail = normalizeEmail(email);
        if (normalizedEmail.isEmpty()) {
            return SendResult.INVALID_EMAIL;
        }
        if (emailSender == null) {
            throw new IllegalStateException(
                    "EmailSender bean is required to send email verification codes; configure spring.mail.* or register one");
        }
        boolean captchaRequired =
                ClientCodeSettings.bool(client, ClientCodeSettings.EMAIL_REQUIRE_CAPTCHA, issuer.requireCaptcha());
        String clientId = client == null ? null : client.getClientId();
        VerificationCodeIssuer.IssueResult result = issuer.issue(
                tenant,
                normalizedEmail,
                captchaId,
                captchaCode,
                captchaRequired,
                rateLimiter == null ? null : rateLimiter::tryAcquireEmailSendByAddressAndGlobal,
                (normalizedTenant, code, codeTtl) -> emailSender.send(new EmailCodeMessage(
                        normalizedTenant,
                        clientId,
                        normalizedEmail,
                        code,
                        codeTtl,
                        ClientCodeSettings.text(client, ClientCodeSettings.EMAIL_FROM, null),
                        ClientCodeSettings.text(client, ClientCodeSettings.EMAIL_SUBJECT, null),
                        ClientCodeSettings.text(client, ClientCodeSettings.EMAIL_TEXT_TEMPLATE, null))));
        return switch (result) {
            case ISSUED -> SendResult.SENT;
            case INVALID_CAPTCHA -> SendResult.INVALID_CAPTCHA;
            case RATE_LIMITED -> SendResult.RATE_LIMITED;
        };
    }

    /**
     * 直接写入指定验证码（不发送邮件），供编程式自定义发码场景使用。
     *
     * @param tenant 租户标识，可为空
     * @param email 邮箱
     * @param code 明文验证码
     * @throws IllegalArgumentException 邮箱格式无效或验证码为空
     */
    public void storeCode(String tenant, String email, String code) {
        String normalizedEmail = normalizeEmail(email);
        if (normalizedEmail.isEmpty()) {
            throw new IllegalArgumentException("email is invalid");
        }
        issuer.store(tenant, normalizedEmail, code);
    }

    @Override
    public boolean verify(String tenant, String email, String code) {
        return issuer.verify(tenant, normalizeEmail(email), code);
    }

    /**
     * 验证码有效期（秒）。
     *
     * @return 秒数
     */
    public long ttlSeconds() {
        return issuer.ttl().toSeconds();
    }

    /**
     * 规范化并校验邮箱：去掉首尾空格、转小写；格式无效时返回空字符串。
     *
     * <p>只做足以拒绝明显错误和邮件头注入的检查：恰好一个 {@code @}，本地部分与域名非空，域名含点且不以点开头或结尾，
     * 不含空白、控制字符与 {@code ,;<>"}，长度不超过 254（本地部分不超过 64）。</p>
     *
     * @param email 原始邮箱
     * @return 规范化后的邮箱，无效时为空字符串
     */
    public static String normalizeEmail(String email) {
        if (email == null) {
            return "";
        }
        String value = email.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty() || value.length() > MAX_EMAIL_LENGTH) {
            return "";
        }
        int at = value.indexOf('@');
        if (at <= 0 || at != value.lastIndexOf('@') || at > MAX_LOCAL_PART_LENGTH) {
            return "";
        }
        String domain = value.substring(at + 1);
        if (domain.isEmpty() || domain.indexOf('.') < 0 || domain.startsWith(".") || domain.endsWith(".")
                || domain.contains("..")) {
            return "";
        }
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (Character.isWhitespace(ch) || Character.isISOControl(ch) || ",;<>\"".indexOf(ch) >= 0) {
                return "";
            }
        }
        return value;
    }

    /**
     * 邮箱验证码发送结果。
     */
    public enum SendResult {
        /**
         * 发送成功。
         */
        SENT,
        /**
         * 邮箱为空或格式无效。
         */
        INVALID_EMAIL,
        /**
         * 图形验证码缺失或校验未通过。
         */
        INVALID_CAPTCHA,
        /**
         * 处于发送冷却窗口内，或超出客户端 IP / 邮箱 / 全局发码配额。
         */
        RATE_LIMITED
    }
}
