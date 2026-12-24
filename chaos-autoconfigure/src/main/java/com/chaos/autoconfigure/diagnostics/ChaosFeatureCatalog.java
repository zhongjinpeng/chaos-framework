package com.chaos.autoconfigure.diagnostics;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.springframework.util.ClassUtils;

/**
 * Chaos 功能目录：自动装配类与功能名、关键配置的对应关系。
 *
 * <p>功能名与 starter 名保持一致（{@code web} 对应 chaos-web-starter），使用方看到报告就知道该加哪个 starter。
 * 新增自动装配时需要在这里登记，{@code ChaosBuiltInDiagnosticRulesTest} 会校验 imports 清单中的每个自动装配都已登记。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ChaosFeatureCatalog {

    private static final String BASE = "com.chaos.autoconfigure.";

    private static final List<Entry> ENTRIES = List.of(
            entry("web", "web.ChaosWebAutoConfiguration", context -> settings(
                    "rate-limiter", beanTypes(context, "com.chaos.core.ratelimit.RateLimiter"),
                    "idempotent-repository", beanTypes(context, "com.chaos.core.idempotent.IdempotentRepository"),
                    "idempotent-replay", value(context, "chaos.web.idempotent.replay.enabled", "false"),
                    "idempotent-record-store", beanTypes(context, "com.chaos.core.idempotent.IdempotentRecordStore"),
                    "trusted-proxies", count(context, "chaos.web.forwarding.trusted-proxies"),
                    "trust-identity-headers", value(context, "chaos.web.forwarding.trust-identity-headers", "false"),
                    "xss-enabled", value(context, "chaos.web.xss-enabled", "false"))),
            entry("web-reactive", "web.reactive.ChaosWebReactiveAutoConfiguration", context -> settings(
                    "rate-limiter", beanTypes(context, "com.chaos.web.reactive.ratelimit.ReactiveRateLimiter"),
                    "idempotent-repository", beanTypes(context, "com.chaos.web.reactive.idempotent.ReactiveIdempotentRepository"),
                    "security.enabled", value(context, "chaos.security.enabled", "true"),
                    "token.type", value(context, "chaos.security.token.type", "JWT"),
                    "trusted-proxies", count(context, "chaos.web.forwarding.trusted-proxies"),
                    "response-wrap", value(context, "chaos.web.response-wrap-enabled", "true"),
                    "xss-enabled", value(context, "chaos.web.xss-enabled", "true"))),
            entry("excel", "excel.ChaosExcelAutoConfiguration", context -> Map.of()),
            entry("application", "service.ChaosServiceAutoConfiguration", context -> Map.of()),
            entry("tenant", "tenant.ChaosTenantAutoConfiguration", context -> settings(
                    "filter", value(context, "chaos.tenant.filter.enabled", "false"),
                    "status-provider", beanTypes(context, "com.chaos.tenant.TenantStatusProvider"))),
            entry("time", "time.ChaosTimeAutoConfiguration", context -> settings(
                    "zone-id", value(context, "chaos.time.zone-id", "Asia/Shanghai"))),
            entry("audit", "audit.ChaosAuditAutoConfiguration", context -> settings(
                    "publisher", beanTypes(context, "com.chaos.audit.AuditEventPublisher"),
                    "async", value(context, "chaos.audit.async.enabled", "false"))),
            entry("audit-jdbc", "audit.jdbc.ChaosAuditJdbcAutoConfiguration", context -> Map.of()),
            entry("security", "security.ChaosSecurityAutoConfiguration", context -> settings(
                    "token.type", value(context, "chaos.security.token.type", "JWT"),
                    "issuer-uri", endpoint(context, "spring.security.oauth2.resourceserver.jwt.issuer-uri"),
                    "jwk-set-uri", endpoint(context, "spring.security.oauth2.resourceserver.jwt.jwk-set-uri"),
                    "introspection-uri", endpoint(context, "spring.security.oauth2.resourceserver.opaquetoken.introspection-uri"),
                    "revocation-service", beanTypes(context, "com.chaos.security.api.token.JwtRevocationService"),
                    "api-signature", value(context, "chaos.security.api-signature.enabled", "false"),
                    "service-delegation", value(context, "chaos.security.service-delegation.enabled", "false"),
                    "access.admin-roles", count(context, "chaos.security.access.admin-roles"),
                    "access.policies", indexedCount(context, "chaos.security.access.policies", "id"),
                    "access.combining-algorithm",
                    value(context, "chaos.security.access.combining-algorithm", "DENY_OVERRIDES"),
                    "access.wildcard-permission",
                    value(context, "chaos.security.access.wildcard-permission-enabled", "true"),
                    "access.policy-source", value(context, "chaos.security.access.policy-source", "CONFIG"),
                    "access.policy-source-beans",
                    beanTypes(context, "com.chaos.security.api.access.AuthorizationPolicySource"))),
            entry("security-redis", "security.redis.ChaosSecurityRedisAutoConfiguration", context -> Map.of()),
            entry("authorization", "authorization.ChaosAuthorizationAutoConfiguration", context -> settings(
                    "issuer", endpoint(context, "chaos.authorization.issuer"),
                    "token.type", value(context, "chaos.authorization.token.type", "JWT"),
                    "client.store-type", value(context, "chaos.authorization.client.store-type", "MEMORY"))),
            entry("authorization-identity", "authorization.ChaosAuthorizationIdentityAutoConfiguration",
                    context -> settings(
                            "mfa-enabled", value(context, "chaos.authorization.mfa.enabled", "false"),
                            "mfa-store", beanTypes(context, "com.chaos.authorization.mfa.MfaChallengeStore"))),
            entry("gateway", "gateway.ChaosGatewayAutoConfiguration", context -> settings(
                    "auth-enabled", value(context, "chaos.security.enabled", "true"),
                    "token.type", value(context, "chaos.security.token.type", "JWT"),
                    "jwk-set-uri", endpoint(context, "spring.security.oauth2.resourceserver.jwt.jwk-set-uri"),
                    "issuer-uri", endpoint(context, "spring.security.oauth2.resourceserver.jwt.issuer-uri"),
                    "audiences", count(context, "spring.security.oauth2.resourceserver.jwt.audiences"),
                    "rate-limiter", beanTypes(context, "com.chaos.core.ratelimit.RateLimiter"),
                    "trusted-proxies", count(context, "chaos.web.forwarding.trusted-proxies"),
                    "access.enabled", value(context, "chaos.gateway.access.enabled", "false"),
                    "access.rules", indexedCount(context, "chaos.gateway.access.rules", "action"),
                    "access.policies", indexedCount(context, "chaos.gateway.access.policies", "id"))),
            entry("gateway-nacos", "gateway.nacos.ChaosGatewayNacosAutoConfiguration", context -> Map.of()),
            entry("cloud", "cloud.ChaosCloudAutoConfiguration", context -> Map.of()),
            entry("cloud-loadbalancer", "cloud.loadbalancer.ChaosLoadBalancerAutoConfiguration", context -> settings(
                    "gray-enabled", value(context, "chaos.cloud.gray.enabled", "true"))),
            entry("cloud-nacos", "cloud.nacos.ChaosCloudNacosAutoConfiguration", context -> Map.of()),
            entry("mybatis", "mybatis.ChaosMybatisAutoConfiguration", context -> settings(
                    "tenant.enabled", value(context, "chaos.mybatis.tenant.enabled", "true"),
                    "tenant.column", value(context, "chaos.mybatis.tenant.column", "tenant_id"),
                    "pagination.max-limit", value(context, "chaos.mybatis.pagination.max-limit", "500"))),
            entry("redis", "redis.ChaosRedisAutoConfiguration", context -> settings(
                    "key-prefix", value(context, "chaos.redis.key-prefix", "（未配置）"),
                    "two-level-cache", value(context, "chaos.redis.two-level-cache.enabled", "false"))),
            entry("redis-cache", "redis.ChaosRedisCacheAsideAutoConfiguration", context -> settings(
                    "cache-manager", beanTypes(context, "org.springframework.cache.CacheManager"))),
            entry("mq", "mq.ChaosMqAutoConfiguration", context -> settings(
                    "publisher", beanTypes(context, "com.chaos.mq.MessagePublisher"),
                    "context-signature", context.hasBeanOfType("com.chaos.mq.context.ContextHeaderSigner")
                            ? "启用" : "未启用",
                    "trusted-topics", value(context, "chaos.mq.consumer.trusted-topics", "（未配置）"))),
            entry("mq-outbox", "mq.ChaosMqOutboxAutoConfiguration", context -> settings(
                    "dispatcher", context.hasBeanOfType(
                            "com.chaos.autoconfigure.mq.ChaosMqOutboxAutoConfiguration$OutboxDispatchLifecycle")
                            ? "运行" : "未启用",
                    "health", value(context, "chaos.mq.outbox.health.enabled", "true"))),
            entry("metrics", "metrics.ChaosMetricsAutoConfiguration", context -> settings(
                    "reporter", beanTypes(context, "com.chaos.core.metrics.ChaosMetrics"))),
            entry("trace", "trace.ChaosTraceAutoConfiguration", context -> settings(
                    "task-decorator", beanTypes(context, "org.springframework.core.task.TaskDecorator"))),
            entry("job", "job.ChaosJobAutoConfiguration", context -> settings(
                    "scheduling-enabled", value(context, "chaos.job.scheduling-enabled", "true"))),
            entry("process", "process.ChaosProcessAutoConfiguration", context -> settings(
                    "engine", value(context, "chaos.process.engine", "MEMORY"),
                    "store", beanTypes(context, "com.chaos.process.ProcessStore"))),
            entry("storage", "storage.ChaosStorageAutoConfiguration", context -> settings(
                    "provider", value(context, "chaos.storage.provider", "NONE"),
                    "sniff-content-type", value(context, "chaos.storage.sniff-content-type", "true"),
                    "presigned-put-enabled", value(context, "chaos.storage.presigned-put-enabled", "false"))),
            entry("ai", "ai.ChaosAiAutoConfiguration", context -> settings(
                    "default-model", value(context, "chaos.ai.default-model", "（未配置）"),
                    "registry", beanTypes(context, "com.chaos.ai.ChatModels"),
                    "quota-store", beanTypes(context, "com.chaos.ai.support.TokenUsageStore"),
                    "listeners", beanTypes(context, "com.chaos.ai.support.AiCallListener"),
                    "chat-memory", beanTypes(context, "com.chaos.ai.memory.ChatMemory"))),
            entry("ai-rag", "ai.ChaosAiRagAutoConfiguration", context -> settings(
                    "store", beanTypes(context, "com.chaos.ai.rag.VectorStore"),
                    "access-resolver", beanTypes(context, "com.chaos.ai.rag.KnowledgeAccessResolver"))),
            entry("ai-mcp", "ai.ChaosAiMcpAutoConfiguration", context -> settings(
                    "server-enabled", value(context, "chaos.ai.mcp.server.enabled", "false"),
                    "server-tools", value(context, "chaos.ai.mcp.server.tools", "（未配置）"),
                    "confirmation-store", beanTypes(context, "com.chaos.ai.support.ToolConfirmationStore"))),
            entry("feature", "feature.ChaosFeatureAutoConfiguration", context -> settings(
                    "implementation", beanTypes(context, "com.chaos.core.feature.FeatureFlags"))),
            entry("number", "number.ChaosNumberAutoConfiguration", context -> settings(
                    "store", value(context, "chaos.number.store", "MEMORY"))),
            entry("notify", "service.ChaosNotificationAutoConfiguration", context -> settings(
                    "channels", beanTypes(context, "com.chaos.service.notify.NotificationChannel"))),
            entry("notify-outbox", "service.ChaosNotificationOutboxAutoConfiguration", context -> settings(
                    "outbox", beanTypes(context, "com.chaos.service.notify.NotificationOutbox"))),
            entry("file-task", "service.ChaosFileTaskAutoConfiguration", context -> settings(
                    "bucket", value(context, "chaos.service.file-task.bucket", "（未配置）"),
                    "store", value(context, "chaos.service.file-task.store", "memory")))
    );

    private ChaosFeatureCatalog() {
    }

    /**
     * 返回全部登记项（按展示顺序）。
     */
    public static List<Entry> entries() {
        return ENTRIES;
    }

    /**
     * 功能登记项。
     *
     * @param feature 功能名
     * @param autoConfigurationClass 自动装配类全限定名
     * @param settings 关键配置提取函数（返回值会再经过 {@link ChaosSettingMasker} 脱敏）
     */
    public record Entry(
            String feature,
            String autoConfigurationClass,
            Function<ChaosDiagnosticContext, Map<String, String>> settings) {
    }

    private static Entry entry(String feature, String simpleName, Function<ChaosDiagnosticContext, Map<String, String>> settings) {
        return new Entry(feature, BASE + simpleName, settings);
    }

    private static Map<String, String> settings(String... keyValues) {
        Map<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            result.put(keyValues[i], keyValues[i + 1]);
        }
        return result;
    }

    private static String value(ChaosDiagnosticContext context, String property, String defaultValue) {
        String value = context.property(property);
        return value.isEmpty() ? defaultValue : ChaosSettingMasker.mask(property, value);
    }

    private static String endpoint(ChaosDiagnosticContext context, String property) {
        String value = ChaosSettingMasker.endpoint(context.property(property));
        return value.isEmpty() ? "（未配置）" : value;
    }

    /**
     * 统计 {@code <property>[i].<requiredKey>} 形式的配置条数。
     *
     * <p>对象列表无法绑定成 {@code List<String>}，这里按下标探测；策略必须配 id，因此用 id 作为探测键。</p>
     */
    private static String indexedCount(ChaosDiagnosticContext context, String property, String requiredKey) {
        int count = 0;
        while (!context.property(property + "[" + count + "]." + requiredKey).isEmpty()) {
            count++;
        }
        return String.valueOf(count);
    }

    private static String count(ChaosDiagnosticContext context, String property) {
        return String.valueOf(context.listProperty(property).size());
    }

    private static String beanTypes(ChaosDiagnosticContext context, String className) {
        List<String> names = context.beanNamesOfType(className);
        if (names.isEmpty()) {
            return "无";
        }
        return String.join(", ", names.stream().map(name -> simpleTypeName(context, name)).distinct().toList());
    }

    private static String simpleTypeName(ChaosDiagnosticContext context, String beanName) {
        Class<?> type = context.beanFactory().getType(beanName, false);
        return type == null ? beanName : ClassUtils.getUserClass(type).getSimpleName();
    }
}
