package com.chaos.autoconfigure.diagnostics;

import com.chaos.autoconfigure.diagnostics.ChaosFeatureReport.Finding;
import com.chaos.autoconfigure.diagnostics.ChaosFeatureReport.Severity;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;

/**
 * 内置诊断规则。
 *
 * <p>每条规则只针对"很常见、启动时就能判断、但不值得阻断启动"的配置遗漏；必须阻断的问题
 * （例如生产环境使用内存实现）由生产安全检查负责，这里只做上线前的提前提示。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ChaosBuiltInDiagnosticRules {

    static final String IN_MEMORY_RATE_LIMITER = "com.chaos.core.ratelimit.support.InMemoryRateLimiter";

    static final String IN_MEMORY_IDEMPOTENT_REPOSITORY =
            "com.chaos.core.idempotent.support.InMemoryIdempotentRepository";

    static final String IN_MEMORY_IDEMPOTENT_RECORD_STORE =
            "com.chaos.core.idempotent.support.InMemoryIdempotentRecordStore";

    static final String NOOP_JWT_REVOCATION_SERVICE = "com.chaos.security.api.token.NoopJwtRevocationService";

    static final String IN_MEMORY_PROCESS_STORE = "com.chaos.process.support.InMemoryProcessStore";

    static final String IN_MEMORY_SEQUENCE_STORE = "com.chaos.core.number.InMemorySequenceStore";

    static final String LOCAL_PUSH_RELAY = "com.chaos.core.push.LocalPushRelay";

    static final String IN_MEMORY_PUSH_TICKET_STORE = "com.chaos.core.push.InMemoryPushTicketStore";

    static final String IN_MEMORY_FILE_TASK_REPOSITORY = "com.chaos.service.task.InMemoryFileTaskRepository";

    static final String IN_MEMORY_NONCE_STORE = "com.chaos.security.api.signature.InMemoryNonceStore";

    static final String IN_MEMORY_REACTIVE_RATE_LIMITER =
            "com.chaos.web.reactive.ratelimit.InMemoryReactiveRateLimiter";

    static final String IN_MEMORY_REACTIVE_IDEMPOTENT_REPOSITORY =
            "com.chaos.web.reactive.idempotent.InMemoryReactiveIdempotentRepository";

    static final String LOCAL_OBJECT_STORAGE_CLIENT = "com.chaos.storage.local.LocalObjectStorageClient";

    static final String POLICY_ENFORCING_STORAGE_CLIENT = "com.chaos.storage.PolicyEnforcingObjectStorageClient";

    static final String CHAOS_WEB_MARKER = "com.chaos.web.filter.TraceFilter";

    static final String CHAOS_WEB_REACTIVE_MARKER = "com.chaos.web.reactive.filter.ReactiveTraceWebFilter";

    static final String AUTHORIZATION_POLICY_SOURCE = "com.chaos.security.api.access.AuthorizationPolicySource";

    static final String API_CREDENTIAL_PROVIDER = "com.chaos.security.api.signature.ApiCredentialProvider";

    static final String STATIC_API_CREDENTIAL_PROVIDER =
            "com.chaos.security.api.signature.StaticApiCredentialProvider";

    static final String NOOP_TENANT_STATUS_PROVIDER = "com.chaos.tenant.NoopTenantStatusProvider";

    private static final List<Map.Entry<String, String>> DEV_ONLY_BEAN_TYPES = List.of(
            Map.entry(IN_MEMORY_RATE_LIMITER, "InMemoryRateLimiter"),
            Map.entry(IN_MEMORY_IDEMPOTENT_REPOSITORY, "InMemoryIdempotentRepository"),
            Map.entry(IN_MEMORY_IDEMPOTENT_RECORD_STORE, "InMemoryIdempotentRecordStore"),
            Map.entry(NOOP_JWT_REVOCATION_SERVICE, "NoopJwtRevocationService"),
            Map.entry(NOOP_TENANT_STATUS_PROVIDER, "NoopTenantStatusProvider"),
            Map.entry(IN_MEMORY_PROCESS_STORE, "InMemoryProcessStore"),
            Map.entry(IN_MEMORY_SEQUENCE_STORE, "InMemorySequenceStore"),
            Map.entry(LOCAL_PUSH_RELAY, "LocalPushRelay"),
            Map.entry(IN_MEMORY_PUSH_TICKET_STORE, "InMemoryPushTicketStore"),
            Map.entry(IN_MEMORY_FILE_TASK_REPOSITORY, "InMemoryFileTaskRepository"),
            Map.entry(IN_MEMORY_NONCE_STORE, "InMemoryNonceStore"),
            Map.entry(IN_MEMORY_REACTIVE_RATE_LIMITER, "InMemoryReactiveRateLimiter"),
            Map.entry(IN_MEMORY_REACTIVE_IDEMPOTENT_REPOSITORY, "InMemoryReactiveIdempotentRepository"));

    private ChaosBuiltInDiagnosticRules() {
    }

    /**
     * 返回全部内置规则。
     */
    public static List<ChaosDiagnosticRule> all() {
        return List.of(
                ChaosBuiltInDiagnosticRules::redisKeyPrefix,
                ChaosBuiltInDiagnosticRules::developmentOnlyImplementations,
                ChaosBuiltInDiagnosticRules::gatewayJwtIssuerAndAudience,
                ChaosBuiltInDiagnosticRules::trustedProxies,
                ChaosBuiltInDiagnosticRules::productionSafetyRelaxed,
                ChaosBuiltInDiagnosticRules::servletLibraryInReactiveApplication,
                ChaosBuiltInDiagnosticRules::synchronousJdbcAudit,
                ChaosBuiltInDiagnosticRules::auditWithoutPersistence,
                ChaosBuiltInDiagnosticRules::gatewayPreAuthRateLimit,
                ChaosBuiltInDiagnosticRules::missingAuthorizationPolicySource,
                ChaosBuiltInDiagnosticRules::unencryptedRedisJwkStore,
                ChaosBuiltInDiagnosticRules::nacosIsolation);
    }

    /**
     * Redis key 前缀为空：多个服务共用 Redis 时幂等、锁、限流 key 会互相覆盖。
     */
    static List<Finding> redisKeyPrefix(ChaosDiagnosticContext context) {
        if (!context.isEnabled("redis") || !context.property("chaos.redis.key-prefix").isEmpty()) {
            return List.of();
        }
        return List.of(new Finding(Severity.WARN, "redis",
                "chaos.redis.key-prefix 未配置，多个服务共用同一 Redis 时幂等、分布式锁、限流 key 可能互相覆盖",
                "配置 chaos.redis.key-prefix=${spring.application.name}"));
    }

    /**
     * 非生产环境使用了只适用于开发的实现：现在能跑，但切到生产 profile 后会被生产安全检查阻断启动。
     */
    static List<Finding> developmentOnlyImplementations(ChaosDiagnosticContext context) {
        if (context.productionMode()) {
            return List.of();
        }
        List<String> implementations = new ArrayList<>();
        for (Map.Entry<String, String> entry : DEV_ONLY_BEAN_TYPES) {
            if (context.hasBeanOfType(entry.getKey())) {
                implementations.add(entry.getValue());
            }
        }
        if (hasLocalObjectStorageBean(context)) {
            implementations.add("LocalObjectStorageClient");
        }
        if (implementations.isEmpty()) {
            return List.of();
        }
        return List.of(new Finding(Severity.INFO, "production-safety",
                "当前使用开发用实现 " + String.join("、", implementations) + "，以生产 profile 启动时会被生产安全检查阻断",
                "上线前引入 chaos-redis-starter 并配置 spring.data.redis.*，或将流程/单号/文件任务/对象存储切换为 JDBC / MinIO / OSS 生产实现"));
    }

    private static boolean hasLocalObjectStorageBean(ChaosDiagnosticContext context) {
        if (context.hasBeanOfType(LOCAL_OBJECT_STORAGE_CLIENT)) {
            return true;
        }
        ClassLoader classLoader = context.classLoader();
        if (!(context.beanFactory() instanceof ConfigurableBeanFactory configurable)
                || !ClassUtils.isPresent(POLICY_ENFORCING_STORAGE_CLIENT, classLoader)
                || !ClassUtils.isPresent(LOCAL_OBJECT_STORAGE_CLIENT, classLoader)) {
            return false;
        }
        Class<?> localType = ClassUtils.resolveClassName(LOCAL_OBJECT_STORAGE_CLIENT, classLoader);
        Class<?> enforcingType = ClassUtils.resolveClassName(POLICY_ENFORCING_STORAGE_CLIENT, classLoader);
        Method delegateMethod = ReflectionUtils.findMethod(enforcingType, "delegate");
        if (delegateMethod == null) {
            return false;
        }
        for (String beanName : context.beanNamesOfType(POLICY_ENFORCING_STORAGE_CLIENT)) {
            Object singleton = configurable.getSingleton(beanName);
            if (enforcingType.isInstance(singleton)) {
                Object delegate = ReflectionUtils.invokeMethod(delegateMethod, singleton);
                if (localType.isInstance(delegate)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 声明了 Redis 策略来源或动态开放 API 凭据来源，但容器里没有任何对应的动态源 Bean。
     *
     * <p>这种组合不会报错，只是所有动态策略或 Redis 凭据静默失效——写在 Redis 里的拒绝规则一条都不生效，
     * 而日志里什么都看不到。最常见的原因是没引入 chaos-redis-starter（没有 StringRedisTemplate）。</p>
     */
    static List<Finding> missingAuthorizationPolicySource(ChaosDiagnosticContext context) {
        List<Finding> findings = new ArrayList<>();
        if ("REDIS".equals(normalize(context.property("chaos.security.access.policy-source"), "CONFIG"))
                && !context.hasBeanOfType(AUTHORIZATION_POLICY_SOURCE)) {
            findings.add(new Finding(Severity.WARN, "security",
                    "chaos.security.access.policy-source=redis 但容器中没有 AuthorizationPolicySource，"
                            + "Redis 里的授权策略全部不生效（包括 DENY 规则）",
                    "引入 chaos-redis-starter 并配置 spring.data.redis.*，或把 chaos.security.access.policy-source 改回 config"));
        }
        if ("REDIS".equals(normalize(context.property("chaos.gateway.access.policy-source"), "CONFIG"))
                && !context.hasBeanOfType(AUTHORIZATION_POLICY_SOURCE)) {
            findings.add(new Finding(Severity.WARN, "gateway",
                    "chaos.gateway.access.policy-source=redis 但容器中没有 AuthorizationPolicySource，"
                            + "网关 Redis 动态授权策略全部不生效（包括 DENY 规则）",
                    "引入 chaos-redis-starter 并配置 spring.data.redis.*，或把 chaos.gateway.access.policy-source 改回 config"));
        }
        if ("REDIS".equals(normalize(context.property("chaos.security.api-signature.credential-source"), "CONFIG"))
                && !hasDynamicApiCredentialProvider(context)) {
            findings.add(new Finding(Severity.WARN, "security",
                    "chaos.security.api-signature.credential-source=redis 但容器中没有 Redis / 自定义 ApiCredentialProvider，"
                            + "Redis 中的开放 API 调用方凭据不会生效",
                    "引入 chaos-redis-starter 并配置 spring.data.redis.*，或把 chaos.security.api-signature.credential-source 改回 config"));
        }
        return findings;
    }

    private static boolean hasDynamicApiCredentialProvider(ChaosDiagnosticContext context) {
        List<String> providerBeans = context.beanNamesOfType(API_CREDENTIAL_PROVIDER);
        if (providerBeans.isEmpty()) {
            return false;
        }
        List<String> staticBeans = context.beanNamesOfType(STATIC_API_CREDENTIAL_PROVIDER);
        return providerBeans.size() > staticBeans.size();
    }

    /**
     * 授权服务器使用 Redis 共享 JWK 但未配置加密密钥：签名私钥以明文 JSON 保存在 Redis，
     * 任何能读 Redis 的人（备份、只读账号、运维脚本）都能伪造任意用户的 token。
     */
    static List<Finding> unencryptedRedisJwkStore(ChaosDiagnosticContext context) {
        boolean redisStore = "REDIS".equals(normalize(context.property("chaos.authorization.jwk.store-type"), "LOCAL"));
        if (!context.isEnabled("authorization") || !redisStore
                || !context.property("chaos.authorization.jwk.redis-encryption-key").isEmpty()) {
            return List.of();
        }
        return List.of(new Finding(Severity.WARN, "authorization",
                "Redis JWK 存储未配置加密密钥，JWT 签名私钥以明文保存在 Redis，能读取 Redis 的人可以伪造任意 token"
                        + "（生产模式启动会被拦截，放行名称 plaintext-redis-jwk）",
                "配置 chaos.authorization.jwk.redis-encryption-key（openssl rand -base64 32，所有实例相同，建议用环境变量注入）。"
                        + "新建的 JWKSet 直接以密文写入；Redis 中已有的明文 JWKSet 不会自动迁移，"
                        + "需在全部实例配好密钥后再开启 chaos.authorization.jwk.redis-encryption-migrate=true 并重启"));
    }

    /**
     * JDBC 审计已开启但仍是同步写入：每次登录、每次权限拒绝都会在请求线程内多一次数据库写入。
     */
    static List<Finding> synchronousJdbcAudit(ChaosDiagnosticContext context) {
        if (!context.booleanProperty("chaos.audit.jdbc.enabled", false)
                || context.booleanProperty("chaos.audit.async.enabled", false)) {
            return List.of();
        }
        return List.of(new Finding(Severity.WARN, "audit",
                "chaos.audit.jdbc 已开启但审计仍同步写入，每次登录和权限拒绝都会在请求线程内多一次数据库写入，"
                        + "扫描器批量请求未授权接口时会放大为持续写库",
                "配置 chaos.audit.async.enabled=true 改为异步发布（队列满时丢弃并计入指标，不阻塞业务）"));
    }

    /**
     * 生产模式下审计只写应用日志：日志轮转或采集丢失后登录、权限拒绝、操作记录无从追溯，也无法按条件查询。
     */
    static List<Finding> auditWithoutPersistence(ChaosDiagnosticContext context) {
        if (!context.productionMode()
                || !context.booleanProperty("chaos.audit.enabled", true)
                || context.booleanProperty("chaos.audit.jdbc.enabled", false)
                || !context.hasBeanOfType("com.chaos.audit.LoggingAuditEventPublisher")) {
            return List.of();
        }
        return List.of(new Finding(Severity.WARN, "audit",
                "生产模式下审计事件只写入应用日志（AUDIT_LOG），没有持久化存储，日志轮转后无法追溯和查询",
                "配置 chaos.audit.jdbc.enabled=true 落库（建议同时开启 chaos.audit.async.enabled），"
                        + "或提供自定义 AuditEventPublisher 写入 MQ / 日志平台；确认由日志平台长期留存时可忽略"));
    }

    /**
     * 生产模式的网关没有开启鉴权前限流：全局限流排在令牌校验之后，随机 token 的洪水不计数，
     * 每个请求都会打到验签或授权服务器的 introspection 上。
     */
    static List<Finding> gatewayPreAuthRateLimit(ChaosDiagnosticContext context) {
        if (!context.productionMode() || !context.isEnabled("gateway")
                || !context.booleanProperty("chaos.security.enabled", true)) {
            return List.of();
        }
        String configured = context.property("chaos.gateway.rate-limit.pre-auth-permits-per-second");
        if (!configured.isEmpty() && !"0".equals(configured.trim())) {
            return List.of();
        }
        return List.of(new Finding(Severity.WARN, "gateway",
                "网关未开启鉴权前限流：全局限流在令牌校验之后才计数，伪造 token 的请求洪水不受任何限流约束",
                "配置 chaos.gateway.rate-limit.pre-auth-permits-per-second（按单个客户端 IP 的合理峰值设置，例如 50），"
                        + "网关在负载均衡之后时同时配置 chaos.web.forwarding.trusted-proxies"));
    }

    /**
     * 网关、WebFlux 或 Servlet 资源服务器开启 JWT 验签但没有限定签发方或受众。
     */
    static List<Finding> gatewayJwtIssuerAndAudience(ChaosDiagnosticContext context) {
        List<Finding> findings = new ArrayList<>();
        boolean jwtValidation = context.booleanProperty("chaos.security.enabled", true)
                && "JWT".equals(normalize(context.property("chaos.security.token.type"), "JWT"))
                && (context.property("spring.security.oauth2.resourceserver.jwt.issuer-uri").isEmpty()
                        || context.listProperty("spring.security.oauth2.resourceserver.jwt.audiences").isEmpty());
        if (jwtValidation && context.isEnabled("gateway")) {
            findings.add(new Finding(Severity.WARN, "gateway",
                    "网关 JWT 校验未限定签发方或受众，同一 JWKS 为其他客户端签发的 token 也能通过网关",
                    "配置 spring.security.oauth2.resourceserver.jwt.issuer-uri（与授权服务器 chaos.authorization.issuer 一致）"
                            + "和 spring.security.oauth2.resourceserver.jwt.audiences"));
        }
        if (jwtValidation && context.isEnabled("security") && !context.isEnabled("web-reactive")
                && !context.isEnabled("gateway")
                && (!context.property("spring.security.oauth2.resourceserver.jwt.issuer-uri").isEmpty()
                        || !context.property("spring.security.oauth2.resourceserver.jwt.jwk-set-uri").isEmpty()
                        || !context.property("spring.security.oauth2.resourceserver.jwt.public-key-location").isEmpty())) {
            findings.add(new Finding(Severity.WARN, "security",
                    "Servlet 资源服务器 JWT 校验未限定签发方或受众，同一 JWKS 为其他客户端签发的 token 也能通过；"
                            + "生产模式启动会被拦截（放行名称 jwt-issuer-audience-unrestricted）",
                    "配置 spring.security.oauth2.resourceserver.jwt.issuer-uri 和 spring.security.oauth2.resourceserver.jwt.audiences"));
        }
        if (jwtValidation && context.isEnabled("web-reactive")) {
            findings.add(new Finding(Severity.WARN, "web-reactive",
                    "WebFlux 资源服务器 JWT 校验未限定签发方或受众，生产模式启动会被拦截",
                    "配置 spring.security.oauth2.resourceserver.jwt.issuer-uri 和 spring.security.oauth2.resourceserver.jwt.audiences"));
        }
        return findings;
    }

    /**
     * 部署在代理之后却没有配置可信代理：客户端 IP 取到的是代理地址，黑名单与按 IP 限流失效；
     * 服务开启了信任身份头却没有可信代理时，身份头永远不会被采纳。
     *
     * <p>Servlet、WebFlux、网关与授权服务器共用 {@code chaos.web.forwarding.trusted-proxies}。</p>
     */
    static List<Finding> trustedProxies(ChaosDiagnosticContext context) {
        List<Finding> findings = new ArrayList<>();
        String strategy = normalize(context.property("server.forward-headers-strategy"), "NONE");
        boolean behindProxy = !"NONE".equals(strategy);
        boolean trustedEmpty = context.listProperty("chaos.web.forwarding.trusted-proxies").isEmpty();
        for (String feature : List.of("gateway", "web", "web-reactive")) {
            if (behindProxy && context.isEnabled(feature) && trustedEmpty) {
                findings.add(new Finding(Severity.INFO, feature,
                        "已配置 server.forward-headers-strategy，但 chaos.web.forwarding.trusted-proxies 为空，"
                                + "黑名单、限流与日志中的客户端 IP 为代理地址",
                        "把网关、负载均衡或 Ingress 的网段加入 chaos.web.forwarding.trusted-proxies，例如 10.0.0.0/8"));
            }
        }
        for (String feature : List.of("web", "web-reactive")) {
            if (context.isEnabled(feature)
                    && context.booleanProperty("chaos.web.forwarding.trust-identity-headers", false)
                    && trustedEmpty) {
                findings.add(new Finding(Severity.WARN, feature,
                        "开启了 chaos.web.forwarding.trust-identity-headers，但没有配置可信代理，身份头不会被采纳",
                        "配置 chaos.web.forwarding.trusted-proxies 为网关所在网段；服务可被外部直接访问时不要开启信任身份头"));
            }
        }
        // 授权服务器的认证端点配额按客户端 IP 计数；生产上几乎总在网关/Ingress 之后，不配置可信代理时所有用户共用代理 IP 的配额，
        // 一个人刷登录就能让所有人登录被限流
        if (context.isEnabled("authorization")
                && (behindProxy || context.productionMode())
                && trustedEmpty) {
            findings.add(new Finding(Severity.WARN, "authorization",
                    "chaos.web.forwarding.trusted-proxies 为空：在代理之后部署时，认证端点配额按代理 IP 计数，所有用户共用一份配额",
                    "把网关、负载均衡或 Ingress 的网段加入 chaos.web.forwarding.trusted-proxies，例如 10.0.0.0/8；"
                            + "授权服务器直接对外暴露时可忽略"));
        }
        return findings;
    }

    /**
     * 生产模式下放宽了生产安全检查。
     */
    static List<Finding> productionSafetyRelaxed(ChaosDiagnosticContext context) {
        if (!context.productionMode()) {
            return List.of();
        }
        List<Finding> findings = new ArrayList<>();
        if (!context.booleanProperty("chaos.production-safety.enabled", true)) {
            findings.add(new Finding(Severity.WARN, "production-safety",
                    "生产模式下 chaos.production-safety.enabled=false，全局生产安全检查已被关闭",
                    "删除 chaos.production-safety.enabled=false 恢复生产安全检查"));
        }
        if (!context.booleanProperty("chaos.production-safety.fail-fast", true)) {
            findings.add(new Finding(Severity.WARN, "production-safety",
                    "生产模式下 chaos.production-safety.fail-fast=false，危险的开发用实现只会告警、不会阻断启动",
                    "迁移完成后删除该配置，恢复默认 fail-fast"));
        }
        if (context.booleanProperty("chaos.production-safety.allow-unsafe-defaults", false)) {
            findings.add(new Finding(Severity.WARN, "production-safety",
                    "生产模式下 chaos.production-safety.allow-unsafe-defaults=true，生产安全检查被整体跳过",
                    "迁移完成后删除该配置"));
        }
        List<String> allowed = context.listProperty("chaos.production-safety.allowed-unsafe-defaults");
        if (!allowed.isEmpty()) {
            findings.add(new Finding(Severity.WARN, "production-safety",
                    "生产模式下 chaos.production-safety.allowed-unsafe-defaults 放行了 " + String.join(", ", allowed),
                    "迁移完成后逐项删除放行名称"));
        }
        return findings;
    }

    /**
     * WebFlux 与 Servlet Web 库双向混用检测：响应式应用混入 chaos-web，或 Servlet 应用混入 chaos-web-reactive。
     */
    static List<Finding> servletLibraryInReactiveApplication(ChaosDiagnosticContext context) {
        List<Finding> findings = new ArrayList<>();
        ClassLoader classLoader = context.classLoader();
        if (context.isEnabled("gateway") && ClassUtils.isPresent(CHAOS_WEB_MARKER, classLoader)) {
            findings.add(new Finding(Severity.WARN, "web",
                    "网关（WebFlux）应用的类路径中存在 chaos-web（Servlet），chaos-web 的过滤器与拦截器不会生效",
                    "网关服务移除 chaos-web-starter / chaos-web-service-starter，只保留 chaos-gateway-starter"));
        } else if (context.isEnabled("web-reactive") && ClassUtils.isPresent(CHAOS_WEB_MARKER, classLoader)) {
            findings.add(new Finding(Severity.WARN, "web",
                    "响应式（WebFlux）应用的类路径中存在 chaos-web（Servlet），chaos-web 的过滤器与拦截器不会生效",
                    "响应式服务移除 chaos-web-starter / chaos-web-service-starter，只保留 chaos-web-reactive 相关依赖"));
        }
        if (context.isEnabled("web") && ClassUtils.isPresent(CHAOS_WEB_REACTIVE_MARKER, classLoader)) {
            findings.add(new Finding(Severity.WARN, "web-reactive",
                    "Servlet 应用的类路径中存在 chaos-web-reactive（WebFlux），响应式 WebFilter 与全局异常处理不会生效",
                    "Servlet 业务服务移除 chaos-web-reactive / chaos-cloud-reactive-starter 依赖"));
        }
        return findings;
    }

    /**
     * Nacos 未配置命名空间或在生产模式下仍使用 DEFAULT_GROUP：不同环境的服务注册与配置可能互相串扰。
     */
    static List<Finding> nacosIsolation(ChaosDiagnosticContext context) {
        if (!context.isEnabled("cloud-nacos") && !context.isEnabled("gateway-nacos")) {
            return List.of();
        }
        List<Finding> findings = new ArrayList<>();
        String discoveryNs = context.property("spring.cloud.nacos.discovery.namespace");
        String configNs = context.property("spring.cloud.nacos.config.namespace");
        if (discoveryNs.isEmpty() && configNs.isEmpty()) {
            findings.add(new Finding(
                    context.productionMode() ? Severity.WARN : Severity.INFO,
                    "cloud-nacos",
                    "未配置 Nacos namespace，服务注册与配置会落入 public 默认命名空间，不同环境容易串扰",
                    "按环境显式配置 spring.cloud.nacos.discovery.namespace 与 spring.cloud.nacos.config.namespace"));
        }
        if (context.productionMode() && usesDefaultNacosGroup(context)) {
            findings.add(new Finding(
                    Severity.WARN,
                    "cloud-nacos",
                    "生产模式下仍使用 Nacos DEFAULT_GROUP，建议按业务域或环境分组隔离配置与服务实例",
                    "显式配置 chaos.nacos.group 及 spring.cloud.nacos.{discovery,config}.group 为非 DEFAULT_GROUP 值"));
        }
        return findings;
    }

    private static boolean usesDefaultNacosGroup(ChaosDiagnosticContext context) {
        String chaosGroup = normalize(context.property("chaos.nacos.group"), "DEFAULT_GROUP");
        String discoveryGroup = normalize(context.property("spring.cloud.nacos.discovery.group"), "DEFAULT_GROUP");
        String configGroup = normalize(context.property("spring.cloud.nacos.config.group"), "DEFAULT_GROUP");
        return "DEFAULT_GROUP".equals(chaosGroup)
                && "DEFAULT_GROUP".equals(discoveryGroup)
                && "DEFAULT_GROUP".equals(configGroup);
    }

    private static String normalize(String value, String defaultValue) {
        return value == null || value.isBlank() ? defaultValue : value.trim().toUpperCase(Locale.ROOT);
    }
}
