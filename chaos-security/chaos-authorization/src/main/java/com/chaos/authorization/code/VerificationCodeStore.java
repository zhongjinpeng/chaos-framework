package com.chaos.authorization.code;

import java.time.Duration;

/**
 * 一次性登录验证码存储端口：只保存验证码的单向摘要和发送冷却状态，与发送渠道（短信、邮件）无关。
 *
 * <p>{@code target} 是渠道内规范化后的接收地址，例如手机号或小写邮箱。每个渠道使用独立的存储实例（不同 key 前缀），
 * 同一地址在不同渠道的验证码互不影响。</p>
 *
 * @author Michael
 * @since 4.3.0
 */
public interface VerificationCodeStore {

    /**
     * 尝试获取发送冷却锁。
     *
     * @param tenant 租户标识，可为空字符串
     * @param target 规范化后的接收地址
     * @param cooldown 冷却时长；为 {@code null} 或非正数时直接允许发送
     * @return 未处于冷却期并成功占位时返回 {@code true}
     */
    boolean tryAcquireSendCooldown(String tenant, String target, Duration cooldown);

    /**
     * 释放刚占用的发送冷却锁：占用冷却后发码被配额拒绝或发送失败时调用。
     *
     * <p>默认不处理（冷却锁到期自然释放），自定义实现可覆盖。</p>
     *
     * @param tenant 租户标识，可为空字符串
     * @param target 规范化后的接收地址
     */
    default void releaseSendCooldown(String tenant, String target) {
    }

    /**
     * 保存验证码单向摘要，覆盖同一地址之前未使用的验证码。
     *
     * @param tenant 租户标识，可为空字符串
     * @param target 规范化后的接收地址
     * @param codeDigest 验证码 SHA-256 摘要
     * @param ttl 有效期
     */
    void save(String tenant, String target, String codeDigest, Duration ttl);

    /**
     * 校验并一次性消费验证码摘要（匹配成功后立即移除，防止重放）。
     *
     * @param tenant 租户标识，可为空字符串
     * @param target 规范化后的接收地址
     * @param codeDigest 待校验验证码的 SHA-256 摘要
     * @return 命中且未过期时返回 {@code true}
     */
    boolean consume(String tenant, String target, String codeDigest);
}
