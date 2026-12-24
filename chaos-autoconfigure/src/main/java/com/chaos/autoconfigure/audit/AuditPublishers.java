package com.chaos.autoconfigure.audit;

import com.chaos.audit.DefaultAuditAttributeSanitizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import com.chaos.audit.AsyncAuditEventPublisher;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.core.metrics.ChaosMetrics;

/**
 * 审计发布器装配辅助。
 *
 * <p>日志发布器与 JDBC 发布器由两个自动装配分别注册，异步包装对两者都适用。
 * 把包装逻辑收在这里，避免两处各写一遍导致行为漂移——例如只给其中一个加了异步。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class AuditPublishers {

    private AuditPublishers() {
    }

    /**
     * 按配置决定是否用异步发布器包装。
     *
     * @param delegate 真正执行写入的发布器
     * @param properties 审计配置
     * @param metrics 治理指标上报端口，可为 {@code null}
     * @return 开启异步时返回包装后的发布器，否则原样返回
     */
    public static AuditEventPublisher wrap(
            AuditEventPublisher delegate, ChaosAuditProperties properties, ChaosMetrics metrics) {
        return wrap(delegate, properties, metrics, null);
    }

    /**
     * 按配置决定是否用异步发布器包装，并指定队列满时的降级发布器。
     *
     * @param delegate 真正执行写入的发布器
     * @param properties 审计配置
     * @param metrics 治理指标上报端口，可为 {@code null}
     * @param overflowFallback 队列满时接收被丢弃事件的发布器（通常是日志发布器），可为 {@code null}
     * @return 开启异步时返回包装后的发布器，否则原样返回
     * @since 4.4.0
     */
    public static AuditEventPublisher wrap(
            AuditEventPublisher delegate, ChaosAuditProperties properties, ChaosMetrics metrics,
            AuditEventPublisher overflowFallback) {
        if (!properties.getAsync().isEnabled()) {
            return delegate;
        }
        return new AsyncAuditEventPublisher(
                delegate, properties.getAsync().getQueueCapacity(), metrics, overflowFallback);
    }

    /**
     * 按 {@code chaos.audit.sanitizer.*} 创建默认脱敏器：在给定关键字之上追加业务关键字。
     *
     * @param baseKeywords 包含匹配的基础关键字（内置默认值，或 {@code chaos.audit.jdbc.sensitive-keywords}）
     * @param maskValue 脱敏占位值
     * @param sanitizer 脱敏配置
     * @return 脱敏器
     * @since 4.4.0
     */
    public static DefaultAuditAttributeSanitizer sanitizer(
            Collection<String> baseKeywords, String maskValue, ChaosAuditProperties.Sanitizer sanitizer) {
        List<String> keywords = new ArrayList<>(baseKeywords);
        keywords.addAll(sanitizer.getAdditionalSensitiveKeywords());
        List<String> exactKeys = new ArrayList<>(DefaultAuditAttributeSanitizer.DEFAULT_EXACT_SENSITIVE_KEYS);
        exactKeys.addAll(sanitizer.getAdditionalExactKeys());
        List<String> personal = new ArrayList<>();
        if (sanitizer.isMaskPersonalIdentifiers()) {
            personal.addAll(DefaultAuditAttributeSanitizer.DEFAULT_PERSONAL_IDENTIFIER_KEYWORDS);
            personal.addAll(sanitizer.getAdditionalPersonalIdentifierKeywords());
        }
        return new DefaultAuditAttributeSanitizer(keywords, exactKeys, personal, maskValue);
    }
}
