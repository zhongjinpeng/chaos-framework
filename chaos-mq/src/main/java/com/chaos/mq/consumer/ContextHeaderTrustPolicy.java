package com.chaos.mq.consumer;

import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * 消费端上下文消息头信任策略：决定是否把消息头中的租户、用户写入消费线程的请求上下文。
 *
 * <p>租户 / 用户上下文会驱动 MyBatis 租户改写与数据权限，任何能向 topic 投递消息的一方都能借此冒充其他租户。
 * 只有内部服务写入的 topic 才应受信；外部系统可直接投递的 topic 应排除在外，由业务从可信数据中自行设置租户。
 * trace、灰度标签等不影响数据隔离的头始终还原。</p>
 *
 * <p>规则：{@code trustContextHeaders=false} 时一律不还原；否则 {@code trustedTopics} 为空时信任全部 topic
 * （兼容默认），非空时只信任列出的 topic，条目以 {@code *} 结尾时按前缀匹配。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ContextHeaderTrustPolicy {

    private static final ContextHeaderTrustPolicy TRUST_ALL = new ContextHeaderTrustPolicy(true, List.of());

    private final boolean trustContextHeaders;

    private final List<String> trustedTopics;

    private ContextHeaderTrustPolicy(boolean trustContextHeaders, List<String> trustedTopics) {
        this.trustContextHeaders = trustContextHeaders;
        this.trustedTopics = trustedTopics;
    }

    /**
     * 信任全部 topic 的策略（兼容默认）。
     *
     * @return 信任全部 topic 的策略
     */
    public static ContextHeaderTrustPolicy trustAll() {
        return TRUST_ALL;
    }

    /**
     * 创建信任策略。
     *
     * @param trustContextHeaders 是否还原消息头中的租户 / 用户；{@code false} 时忽略 {@code trustedTopics}
     * @param trustedTopics 受信 topic 列表，为空表示全部受信；以 {@code *} 结尾的条目按前缀匹配
     * @return 信任策略
     */
    public static ContextHeaderTrustPolicy of(boolean trustContextHeaders, Collection<String> trustedTopics) {
        List<String> topics = trustedTopics == null ? List.of() : trustedTopics.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(topic -> !topic.isEmpty())
                .toList();
        return new ContextHeaderTrustPolicy(trustContextHeaders, topics);
    }

    /**
     * 是否信任指定 topic 消息头中的租户 / 用户。
     *
     * @param topic 消息 topic
     * @return 受信返回 {@code true}
     */
    public boolean trusts(String topic) {
        if (!trustContextHeaders) {
            return false;
        }
        if (trustedTopics.isEmpty()) {
            return true;
        }
        if (topic == null) {
            return false;
        }
        for (String trusted : trustedTopics) {
            if (trusted.endsWith("*")
                    ? topic.startsWith(trusted.substring(0, trusted.length() - 1))
                    : trusted.equals(topic)) {
                return true;
            }
        }
        return false;
    }
}
