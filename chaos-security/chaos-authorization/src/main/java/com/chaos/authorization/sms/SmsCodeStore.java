package com.chaos.authorization.sms;

import com.chaos.authorization.code.VerificationCodeStore;
import java.time.Duration;

/**
 * 短信验证码存储端口（仅保存单向哈希摘要与发送冷却状态）。
 *
 * <p>方法与 {@link VerificationCodeStore} 相同，参数 {@code mobile} 即规范化后的手机号；单独的类型让短信与邮件
 * 两个渠道的存储 Bean 可以按类型区分注入。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface SmsCodeStore extends VerificationCodeStore {

    /**
     * 尝试获取同一租户 + 手机号的短信发送冷却锁。
     *
     * @param tenant 租户标识，可为空字符串
     * @param mobile 手机号
     * @param cooldown 冷却时长；为 {@code null} 或非正数时直接允许发送
     * @return 未处于冷却期并成功占位时返回 {@code true}
     */
    @Override
    boolean tryAcquireSendCooldown(String tenant, String mobile, Duration cooldown);

    /**
     * 释放刚占用的发送冷却锁：占用冷却后发码被配额拒绝时调用，被拒绝的请求不应开始冷却。
     *
     * <p>默认不处理（冷却锁到期自然释放），自定义实现可覆盖。</p>
     *
     * @param tenant 租户标识，可为空字符串
     * @param mobile 手机号
     * @since 1.0.0
     */
    @Override
    default void releaseSendCooldown(String tenant, String mobile) {
    }

    /**
     * 保存验证码单向摘要。
     *
     * @param tenant 租户标识，可为空字符串
     * @param mobile 手机号
     * @param codeDigest 验证码 SHA-256 摘要
     * @param ttl 有效期
     */
    @Override
    void save(String tenant, String mobile, String codeDigest, Duration ttl);

    /**
     * 校验并一次性消费验证码摘要（匹配成功后立即移除，防止重放）。
     *
     * @param tenant 租户标识，可为空字符串
     * @param mobile 手机号
     * @param codeDigest 待校验验证码的 SHA-256 摘要
     * @return 命中且未过期时返回 {@code true}
     */
    @Override
    boolean consume(String tenant, String mobile, String codeDigest);
}
