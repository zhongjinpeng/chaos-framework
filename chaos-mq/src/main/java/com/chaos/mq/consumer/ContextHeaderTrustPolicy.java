package com.chaos.mq.consumer;

import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.context.ContextHeaderSigner;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 消费端上下文消息头信任策略：决定是否把消息头中的租户、用户写入消费线程的请求上下文。
 *
 * <p>租户 / 用户上下文会驱动 MyBatis 租户改写与数据权限，任何能向 topic 投递消息的一方都能借此冒充其他租户。
 * 只有内部服务写入的 topic 才应受信；外部系统可直接投递的 topic 应排除在外，由业务从可信数据中自行设置租户。
 * trace、灰度标签等不影响数据隔离的头始终还原。</p>
 *
 * <p>规则（按顺序判定）：</p>
 * <ol>
 *     <li>{@code trustContextHeaders=false} 时一律不还原；</li>
 *     <li>配置了 {@link ContextHeaderSigner} 时，签名有效的消息受信，签名无效的消息不受信（即使 topic 在白名单内）；</li>
 *     <li>没有签名的消息只在 topic 列入 {@code trustedTopics} 时受信，条目以 {@code *} 结尾时按前缀匹配，
 *     单独一个 {@code *} 表示全部 topic。</li>
 * </ol>
 *
 * <p>{@code trustedTopics} 为空表示不信任任何 topic（4.4.0 起的安全默认；此前为空表示信任全部）。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ContextHeaderTrustPolicy {

    private static final Logger log = LoggerFactory.getLogger(ContextHeaderTrustPolicy.class);

    private static final ContextHeaderTrustPolicy TRUST_ALL = new ContextHeaderTrustPolicy(true, List.of("*"), null);

    private static final ContextHeaderTrustPolicy TRUST_NONE = new ContextHeaderTrustPolicy(false, List.of(), null);

    private final boolean trustContextHeaders;

    private final List<String> trustedTopics;

    private final ContextHeaderSigner signer;

    private ContextHeaderTrustPolicy(boolean trustContextHeaders, List<String> trustedTopics,
            ContextHeaderSigner signer) {
        this.trustContextHeaders = trustContextHeaders;
        this.trustedTopics = trustedTopics;
        this.signer = signer;
    }

    /**
     * 信任全部 topic 的策略：只应在所有 topic 都只有内部服务能写入时显式使用。
     *
     * @return 信任全部 topic 的策略
     */
    public static ContextHeaderTrustPolicy trustAll() {
        return TRUST_ALL;
    }

    /**
     * 不信任任何 topic 的策略（未指定策略时的默认值）。
     *
     * @return 不还原租户 / 用户的策略
     * @since 4.4.0
     */
    public static ContextHeaderTrustPolicy trustNone() {
        return TRUST_NONE;
    }

    /**
     * 创建信任策略。
     *
     * @param trustContextHeaders 是否还原消息头中的租户 / 用户；{@code false} 时忽略 {@code trustedTopics}
     * @param trustedTopics 受信 topic 列表，为空表示不信任任何 topic；以 {@code *} 结尾的条目按前缀匹配，
     *                      单独的 {@code *} 表示全部 topic
     * @return 信任策略
     */
    public static ContextHeaderTrustPolicy of(boolean trustContextHeaders, Collection<String> trustedTopics) {
        return of(trustContextHeaders, trustedTopics, null);
    }

    /**
     * 创建带签名校验的信任策略。
     *
     * @param trustContextHeaders 是否还原消息头中的租户 / 用户；{@code false} 时忽略其余参数
     * @param trustedTopics 无签名消息的受信 topic 列表，为空表示无签名消息一律不受信
     * @param signer 上下文消息头签名器；为 {@code null} 时不验签
     * @return 信任策略
     * @since 4.4.0
     */
    public static ContextHeaderTrustPolicy of(boolean trustContextHeaders, Collection<String> trustedTopics,
            ContextHeaderSigner signer) {
        List<String> topics = trustedTopics == null ? List.of() : trustedTopics.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(topic -> !topic.isEmpty())
                .toList();
        return new ContextHeaderTrustPolicy(trustContextHeaders, topics, signer);
    }

    /**
     * 是否不加区分地信任全部 topic 的无签名消息：开启了还原且白名单里有单独的 {@code *}。
     *
     * <p>自动装配在生产模式下据此给出告警：存在外部系统可直接投递的 topic 时，这是一个可被伪造消息头利用的配置。</p>
     *
     * @return 信任全部 topic 返回 {@code true}
     * @since 4.4.0
     */
    public boolean trustsEveryTopic() {
        return trustContextHeaders && trustedTopics.contains("*");
    }

    /**
     * 是否信任指定消息头中的租户 / 用户：先看签名，再看 topic 白名单。
     *
     * @param message 收到的消息
     * @return 受信返回 {@code true}
     * @since 4.4.0
     */
    public boolean trusts(MessageEnvelope<?> message) {
        if (!trustContextHeaders) {
            return false;
        }
        if (signer != null) {
            ContextHeaderSigner.Verification verification = signer.verify(message);
            if (verification == ContextHeaderSigner.Verification.VALID) {
                return true;
            }
            if (verification == ContextHeaderSigner.Verification.INVALID) {
                log.warn("MQ context header signature is invalid, tenant/user headers are ignored: topic={}, "
                        + "messageId={}", message.topic(), message.messageId());
                return false;
            }
        }
        return trusts(message.topic());
    }

    /**
     * 无签名消息所在的 topic 是否受信。
     *
     * @param topic 消息 topic
     * @return 受信返回 {@code true}
     */
    public boolean trusts(String topic) {
        if (!trustContextHeaders || trustedTopics.isEmpty()) {
            return false;
        }
        for (String trusted : trustedTopics) {
            if (trusted.endsWith("*")
                    ? topic != null && topic.startsWith(trusted.substring(0, trusted.length() - 1))
                    : trusted.equals(topic)) {
                return true;
            }
        }
        return false;
    }
}
