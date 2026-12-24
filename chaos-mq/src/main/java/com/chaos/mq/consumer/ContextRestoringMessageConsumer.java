package com.chaos.mq.consumer;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.ContextPropagation;
import com.chaos.core.context.RequestContext;
import com.chaos.mq.MessageEnvelope;
import com.chaos.trace.TraceContext;
import com.chaos.trace.TraceContextSnapshot;
import com.chaos.trace.log.MdcKeys;
import com.chaos.trace.log.MdcSupport;
import java.util.Map;
import java.util.Objects;

/**
 * 在消费期间还原消息头中 trace、租户、用户上下文的消费者包装器。
 *
 * <p>发布端通过 {@link MessageEnvelope#withTraceHeaders()} 把上下文写入消息头，但消费线程是 MQ listener 线程，
 * 没有请求上下文。不还原时日志无法串联 traceId，MyBatis 租户插件在 {@code missing-tenant-behavior=DENY}
 * 下会直接拒绝 SQL。</p>
 *
 * <p>信任边界：消息头可被任何能向 topic 投递消息的一方伪造，默认不还原租户与用户。只有
 * {@link ContextHeaderTrustPolicy} 认可的消息才还原：上下文签名有效（{@code chaos.mq.context-signature.secret}），
 * 或 topic 列入 {@code chaos.mq.consumer.trusted-topics}。未受信的消息只还原 trace 与灰度标签。
 * 消费结束后恢复进入前的上下文，避免 listener 线程复用时串用上一条消息的租户。</p>
 *
 * @param <T> 消息体类型
 * @author Michael
 * @since 1.0.0
 */
public class ContextRestoringMessageConsumer<T> implements MessageConsumer<T> {

    private final MessageConsumer<T> delegate;

    private final String appName;

    private final ContextHeaderTrustPolicy trustPolicy;

    /**
     * 创建不还原租户 / 用户消息头的上下文还原消费者（只还原 trace 与灰度标签）。
     *
     * @param delegate 业务消费者
     * @param appName 当前应用名，写入 MDC
     */
    public ContextRestoringMessageConsumer(MessageConsumer<T> delegate, String appName) {
        this(delegate, appName, ContextHeaderTrustPolicy.trustNone());
    }

    /**
     * 创建上下文还原消费者。
     *
     * @param delegate 业务消费者
     * @param appName 当前应用名，写入 MDC
     * @param trustPolicy 租户 / 用户消息头信任策略，为 {@code null} 时不信任任何 topic
     */
    public ContextRestoringMessageConsumer(MessageConsumer<T> delegate, String appName,
            ContextHeaderTrustPolicy trustPolicy) {
        this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
        this.appName = appName == null ? "" : appName;
        this.trustPolicy = trustPolicy == null ? ContextHeaderTrustPolicy.trustNone() : trustPolicy;
    }

    /**
     * 还原上下文后消费消息，结束后恢复原上下文。
     */
    @Override
    public void consume(MessageEnvelope<T> message) {
        TraceContextSnapshot previous = TraceContext.capture();
        Map<String, String> headers = message.headers();
        boolean trusted = trustPolicy.trusts(message);
        try {
            TraceContext.startServer(
                    headers.get(ChaosHeaders.TRACE_ID),
                    headers.get(ChaosHeaders.TRACEPARENT),
                    headers.get(ChaosHeaders.TRACESTATE),
                    headers.get(ChaosHeaders.BAGGAGE),
                    trusted ? headers.get(ChaosHeaders.TENANT_ID) : null,
                    trusted ? headers.get(ChaosHeaders.USER_ID) : null,
                    appName
            );
            String grayTag = headers.get(ChaosHeaders.GRAY_TAG);
            if (grayTag != null && !grayTag.isBlank()) {
                RequestContext.setGrayTag(grayTag);
                MdcSupport.putIfNotBlank(MdcKeys.GRAY_TAG, RequestContext.grayTag());
            }
            delegate.consume(message);
        } finally {
            // 先彻底清理消费期间写入的所有扩展上下文（租户、数据权限、数据源路由等），再恢复进入前的追踪快照。
            ContextPropagation.clearAll();
            if (previous != null) {
                TraceContext.restore(previous);
            }
        }
    }
}
