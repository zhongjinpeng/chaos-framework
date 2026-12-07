package com.chaos.audit;

import com.chaos.trace.log.MdcKeys;
import com.chaos.trace.log.MdcSupport;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 基于日志的默认审计事件发布器。
 *
 * <p>默认实现不依赖数据库和 MQ，适合作为平台兜底能力。生产环境可以按需替换为持久化发布器。</p>
 *
 * <p>输出前必须经过 {@link AuditAttributeSanitizer} 脱敏并执行单行化清洗，防止密码、令牌泄露以及
 * 通过请求 URI、客户端标识或扩展属性注入换行符伪造 SIEM 审计日志。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class LoggingAuditEventPublisher implements AuditEventPublisher {

    private static final Logger auditLog = LoggerFactory.getLogger("AUDIT_LOG");

    private final AuditAttributeSanitizer attributeSanitizer;

    /**
     * 使用默认脱敏策略创建日志审计发布器。
     */
    public LoggingAuditEventPublisher() {
        this(new DefaultAuditAttributeSanitizer());
    }

    /**
     * 使用指定脱敏策略创建日志审计发布器。
     *
     * @param attributeSanitizer 扩展属性脱敏器
     */
    public LoggingAuditEventPublisher(AuditAttributeSanitizer attributeSanitizer) {
        this.attributeSanitizer = Objects.requireNonNull(attributeSanitizer, "attributeSanitizer must not be null");
    }

    /**
     * 输出结构化审计日志。
     */
    @Override
    public void publish(AuditEvent event) {
        Map<String, String> previousMdc = MdcSupport.copy();
        try {
            MdcSupport.putIfNotBlank(MdcKeys.TRACE_ID, event.traceId());
            auditLog.info(
                    "action={} outcome={} principalId={} tenantId={} clientId={} traceId={} ip={} uri={} reason={} attributes={}",
                    oneLine(event.action()),
                    event.outcome(),
                    oneLine(event.principalId()),
                    oneLine(event.tenantId()),
                    oneLine(event.clientId()),
                    oneLine(event.traceId()),
                    oneLine(event.ip()),
                    oneLine(event.uri()),
                    oneLine(event.reason()),
                    oneLine(String.valueOf(attributeSanitizer.sanitize(event.attributes())))
            );
        } finally {
            MdcSupport.restore(previousMdc);
        }
    }

    /**
     * reason 可能包含异常消息，去掉换行防止伪造审计日志行。
     */
    private static String oneLine(String value) {
        return value == null ? "" : value.replace('\r', ' ').replace('\n', ' ');
    }
}
