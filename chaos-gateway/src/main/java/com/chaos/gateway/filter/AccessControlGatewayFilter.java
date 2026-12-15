package com.chaos.gateway.filter;

import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.AuditOutcome;
import com.chaos.audit.AuditSupport;
import com.chaos.audit.NoopAuditEventPublisher;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.gateway.config.AccessRuleProperties;
import com.chaos.gateway.config.ChaosGatewayProperties;
import com.chaos.security.api.access.AccessEnvironment;
import com.chaos.security.api.access.AuthorizationDecision;
import com.chaos.security.api.access.AuthorizationManager;
import com.chaos.security.api.access.AuthorizationRequest;
import com.chaos.security.api.access.AuthorizationResource;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Gateway 粗粒度鉴权过滤器。
 *
 * <p>按路径 + 方法把请求映射成一个动作，再交给 {@link AuthorizationManager} 做 RBAC/ABAC 判定，
 * 把"整类接口不该进来"的请求挡在网关（例如外网禁止调用导出接口、非管理员不得访问后台路由）。</p>
 *
 * <p>边界：网关只做粗粒度判断——它看不到请求体，也不该为了鉴权去查业务数据。字段级、数据级授权
 * （"只能改自己的订单"）仍由下游服务用 {@code @RequireAccess} 完成，两边共用同一套策略模型。</p>
 *
 * <p>没有命中任何规则的请求直接放行：网关规则是"额外加固"，不是唯一防线，避免漏配一条规则就把整个站点挡死。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class AccessControlGatewayFilter implements GlobalFilter, Ordered {

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final ChaosGatewayProperties properties;

    private final AuthorizationManager authorizationManager;

    private final AuditEventPublisher auditEventPublisher;

    private final ChaosMetrics metrics;

    private final Clock clock;

    private final boolean offloadDecisions;

    /**
     * 创建粗粒度鉴权过滤器。
     */
    public AccessControlGatewayFilter(
            ChaosGatewayProperties properties,
            AuthorizationManager authorizationManager) {
        this(properties, authorizationManager, new NoopAuditEventPublisher(), null, Clock.systemDefaultZone());
    }

    /**
     * 创建粗粒度鉴权过滤器。
     *
     * @param auditEventPublisher 审计事件发布器
     * @param metrics 治理指标上报端口，可为 {@code null}
     */
    public AccessControlGatewayFilter(
            ChaosGatewayProperties properties,
            AuthorizationManager authorizationManager,
            AuditEventPublisher auditEventPublisher,
            ChaosMetrics metrics) {
        this(properties, authorizationManager, auditEventPublisher, metrics, Clock.systemDefaultZone());
    }

    /**
     * 创建支持注入时钟的粗粒度鉴权过滤器。
     *
     * @param properties 网关配置属性
     * @param authorizationManager 授权决策服务
     * @param auditEventPublisher 审计事件发布器
     * @param metrics 治理指标上报端口，可为 {@code null}
     * @param clock 时间属性评估时钟，可为 {@code null}（默认系统默认时区时钟）
     */
    public AccessControlGatewayFilter(
            ChaosGatewayProperties properties,
            AuthorizationManager authorizationManager,
            AuditEventPublisher auditEventPublisher,
            ChaosMetrics metrics,
            Clock clock) {
        this(properties, authorizationManager, auditEventPublisher, metrics, clock, true);
    }

    /**
     * 创建可指定是否把授权决策切换到 boundedElastic 的粗粒度鉴权过滤器。
     *
     * @param properties 网关配置属性
     * @param authorizationManager 授权决策服务
     * @param auditEventPublisher 审计事件发布器
     * @param metrics 治理指标上报端口，可为 {@code null}
     * @param clock 时间属性评估时钟，可为 {@code null}
     * @param offloadDecisions 决策可能阻塞（策略来自 Redis/数据库或自定义实现）时为 {@code true}；
     *                         纯内存策略为 {@code false}，直接在当前线程判定，省去每个请求一次线程切换
     */
    public AccessControlGatewayFilter(
            ChaosGatewayProperties properties,
            AuthorizationManager authorizationManager,
            AuditEventPublisher auditEventPublisher,
            ChaosMetrics metrics,
            Clock clock,
            boolean offloadDecisions) {
        this.offloadDecisions = offloadDecisions;
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.authorizationManager = Objects.requireNonNull(authorizationManager, "authorizationManager must not be null");
        this.auditEventPublisher = auditEventPublisher == null ? new NoopAuditEventPublisher() : auditEventPublisher;
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ChaosGatewayProperties.Access access = properties.getAccess();
        if (!access.isEnabled() || GatewayWhitelistMatcher.isWhitelisted(exchange, properties)) {
            return chain.filter(exchange);
        }
        if (!access.getRules().isEmpty() && GatewayWhitelistMatcher.isAmbiguous(exchange.getRequest())) {
            // 路径歧义（../、;、编码斜杠等）时无法可靠匹配规则；关闭 reject-ambiguous-path 后也必须 fail-closed，
            // 否则 /api/admin/./users 之类的写法会因"没有命中规则"而被放行。
            AuthorizationRequest request = AuthorizationRequest
                    .builder(GatewayExchangeAttributes.authenticatedSubject(exchange), "gateway:ambiguous-path")
                    .build();
            return denied(exchange, request, AuthorizationDecision.deny("ambiguous-path", "ambiguous request path"));
        }
        Optional<AccessRuleProperties> rule = matchRule(exchange, access);
        if (rule.isEmpty()) {
            return chain.filter(exchange);
        }
        AuthorizationRequest request = request(exchange, rule.get());
        // 策略来源可能是 Redis/数据库（缓存过期时同步拉取），不能在 Netty event loop 上执行阻塞调用；
        // 纯内存策略直接判定。
        Mono<AuthorizationDecision> decision = Mono.fromCallable(() -> authorizationManager.decide(request));
        if (offloadDecisions) {
            decision = decision.subscribeOn(Schedulers.boundedElastic());
        }
        return decision
                .flatMap(result -> result.allowed()
                        ? chain.filter(exchange)
                        : denied(exchange, request, result));
    }

    private Optional<AccessRuleProperties> matchRule(
            ServerWebExchange exchange,
            ChaosGatewayProperties.Access access) {
        ServerHttpRequest request = exchange.getRequest();
        String path = request.getURI().getPath();
        String method = request.getMethod().name();
        return access.getRules().stream()
                .filter(rule -> rule != null && rule.getPath() != null && !rule.getPath().isBlank())
                .filter(rule -> rule.getAction() != null && !rule.getAction().isBlank())
                .filter(rule -> GatewayWhitelistMatcher.matches(rule.getPath(), path))
                .filter(rule -> methodMatches(rule, method))
                .findFirst();
    }

    private boolean methodMatches(AccessRuleProperties rule, String method) {
        Set<String> methods = rule.normalizedMethods();
        return methods.isEmpty() || methods.contains(method);
    }

    private AuthorizationRequest request(ServerWebExchange exchange, AccessRuleProperties rule) {
        ServerHttpRequest request = exchange.getRequest();
        Map<String, Object> environment = new LinkedHashMap<>();
        environment.put(AccessEnvironment.CLIENT_IP, ClientIpResolver.resolve(exchange));
        environment.put(AccessEnvironment.HTTP_METHOD, request.getMethod().name());
        environment.put(AccessEnvironment.HTTP_PATH, request.getURI().getPath());
        environment.put(AccessEnvironment.URI, request.getURI().getPath());
        ZonedDateTime now = ZonedDateTime.now(clock);
        environment.put(AccessEnvironment.NOW, now.toInstant().toString());
        environment.put(AccessEnvironment.DATE, now.toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE));
        environment.put(AccessEnvironment.TIME, now.toLocalTime().format(TIME_FORMATTER));
        environment.put(AccessEnvironment.HOUR, now.getHour());
        environment.put(AccessEnvironment.DAY_OF_WEEK, now.getDayOfWeek().name());
        environment.put("epochMillis", now.toInstant().toEpochMilli());
        String tenantId = GatewayExchangeAttributes.authenticatedTenantId(exchange);
        if (!tenantId.isBlank()) {
            environment.put(AccessEnvironment.TENANT_ID, tenantId);
        }
        return AuthorizationRequest.builder(
                        GatewayExchangeAttributes.authenticatedSubject(exchange),
                        rule.getAction().trim())
                .resource(AuthorizationResource.builder(
                                rule.getResourceType() == null ? "" : rule.getResourceType().trim())
                        .id(request.getURI().getPath())
                        .build())
                .contribute(target -> target.putAll(environment))
                .build();
    }

    private Mono<Void> denied(
            ServerWebExchange exchange,
            AuthorizationRequest request,
            AuthorizationDecision decision) {
        metrics.increment(ChaosMeterNames.SECURITY_ACCESS_DENIED, ChaosMeterNames.TAG_SOURCE, "gateway");
        auditEventPublisher.publish(AuditSupport.event(AuditAction.SECURITY_PERMISSION_DENIED, AuditOutcome.DENIED)
                .traceId(GatewayExchangeAttributes.traceId(exchange))
                .principalId(request.subject().userId())
                .tenantId(request.subject().tenantId())
                .uri(exchange.getRequest().getURI().getPath())
                .ip(ClientIpResolver.resolve(exchange))
                .reason(decision.reason().isBlank() ? "access denied" : decision.reason())
                .attributes(Map.of("action", request.action(), "policy", decision.policyId()))
                .build());
        return GatewayErrorResponseWriter.forbidden(exchange);
    }

    /**
     * 在认证过滤器之后执行：需要先拿到 token 中的角色与权限。
     */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 35;
    }
}
