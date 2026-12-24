package com.chaos.gateway.filter;

import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.AuditOutcome;
import com.chaos.audit.AuditSupport;
import com.chaos.audit.NoopAuditEventPublisher;
import com.chaos.core.context.ContextIdentifiers;
import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.gateway.config.ChaosGatewayProperties;
import com.chaos.tenant.TenantAccessDecision;
import com.chaos.tenant.TenantAccessValidator;
import java.util.Locale;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Gateway 租户状态治理过滤器。
 *
 * <p>该过滤器只依赖租户状态端口，不关心租户数据来自数据库、配置中心还是租户中心。</p>
 *
 * <p>租户来源规则：</p>
 * <ul>
 *     <li>已认证 token 中的租户 claim 是唯一可信来源；客户端请求头只表示"想访问的租户"。两者同时存在且不一致时
 *     返回 403，防止 A 租户用户通过自定义租户头冒充 B 租户。</li>
 *     <li>已认证但 token 中没有租户 claim（平台用户、client_credentials 等）且携带了租户请求头时，默认返回 403；
 *     只有开启 {@code chaos.gateway.tenant.allow-authenticated-tenant-selection} 才采信请求头。</li>
 *     <li>匿名访问（没有通过校验的 token）时采信请求头中的租户，校验租户状态后由网关重新写入标准请求头。</li>
 * </ul>
 *
 * <p>所有拒绝都会发布 {@code GATEWAY_TENANT_DENIED} 审计事件。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class TenantGatewayFilter implements GlobalFilter, Ordered {

    private final ChaosGatewayProperties properties;

    private final TenantAccessValidator tenantAccessValidator;

    private final AuditEventPublisher auditEventPublisher;

    private final ChaosMetrics metrics;

    /**
     * 创建租户状态治理过滤器。
     */
    public TenantGatewayFilter(ChaosGatewayProperties properties, TenantAccessValidator tenantAccessValidator) {
        this(properties, tenantAccessValidator, new NoopAuditEventPublisher(), null);
    }

    /**
     * 创建租户状态治理过滤器。
     */
    public TenantGatewayFilter(
            ChaosGatewayProperties properties,
            TenantAccessValidator tenantAccessValidator,
            AuditEventPublisher auditEventPublisher) {
        this(properties, tenantAccessValidator, auditEventPublisher, null);
    }

    /**
     * 创建支持治理指标上报的租户状态治理过滤器。
     *
     * @param properties 网关配置属性
     * @param tenantAccessValidator 租户准入校验器
     * @param auditEventPublisher 审计事件发布器
     * @param metrics 治理指标端口，可为 {@code null}
     */
    public TenantGatewayFilter(
            ChaosGatewayProperties properties,
            TenantAccessValidator tenantAccessValidator,
            AuditEventPublisher auditEventPublisher,
            ChaosMetrics metrics) {
        this.properties = properties;
        this.tenantAccessValidator = tenantAccessValidator;
        this.auditEventPublisher = auditEventPublisher == null ? new NoopAuditEventPublisher() : auditEventPublisher;
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
    }

    /**
     * 校验租户状态，并把租户 ID 写入标准请求头继续透传。
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (!properties.getTenant().isEnabled() || GatewayWhitelistMatcher.isWhitelisted(exchange, properties)) {
            return chain.filter(exchange);
        }
        String authenticatedTenantId = GatewayExchangeAttributes.authenticatedTenantId(exchange);
        String requestedTenantId = resolveRequestedTenantId(exchange);
        if (!authenticatedTenantId.isBlank()
                && !requestedTenantId.isBlank()
                && !authenticatedTenantId.equals(requestedTenantId)) {
            publishMismatchAudit(exchange, authenticatedTenantId, requestedTenantId);
            return GatewayErrorResponseWriter.forbidden(exchange);
        }
        if (authenticatedTenantId.isBlank()
                && !requestedTenantId.isBlank()
                && GatewayExchangeAttributes.isAuthenticated(exchange)
                && !properties.getTenant().isAllowAuthenticatedTenantSelection()) {
            publishSelectionDeniedAudit(exchange, requestedTenantId);
            return GatewayErrorResponseWriter.forbidden(exchange);
        }
        String tenantId = authenticatedTenantId.isBlank() ? requestedTenantId : authenticatedTenantId;
        if (!tenantId.isBlank() && !ContextIdentifiers.isValidIdentifier(tenantId)) {
            // 先做格式校验：畸形租户 ID 直接 400，不进入租户状态查询（否则描述对象构造抛异常，变成 500）。
            metrics.increment(ChaosMeterNames.TENANT_DENIED,
                    ChaosMeterNames.TAG_SOURCE, "gateway",
                    ChaosMeterNames.TAG_REASON, "malformed");
            return GatewayErrorResponseWriter.badRequest(exchange);
        }
        return Mono.fromCallable(() -> tenantAccessValidator.validate(tenantId, properties.getTenant().isFailClosed()))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(decision -> {
                    if (!decision.allowed()) {
                        if (decision.malformed()) {
                            return GatewayErrorResponseWriter.badRequest(exchange);
                        }
                        if (decision.unavailable()) {
                            // 租户状态来源故障不是租户被拒绝：不写拒绝审计，返回 503 让调用方重试。
                            metrics.increment(ChaosMeterNames.TENANT_DENIED,
                                    ChaosMeterNames.TAG_SOURCE, "gateway",
                                    ChaosMeterNames.TAG_REASON, "unavailable");
                            return GatewayErrorResponseWriter.serviceUnavailable(exchange);
                        }
                        publishDeniedAudit(exchange, decision);
                        return GatewayErrorResponseWriter.forbidden(exchange);
                    }
                    String validTenantId = decision.tenant().tenantId();
                    if (authenticatedTenantId.isBlank() && validTenantId != null && !validTenantId.isBlank()) {
                        // 已认证主体（开启 allow-authenticated-tenant-selection）选定的租户视为其身份的一部分；
                        // 匿名请求的租户完全由客户端决定，单独记录，不能被灰度规则、ABAC 当作已认证租户。
                        exchange.getAttributes().put(GatewayExchangeAttributes.isAuthenticated(exchange)
                                ? GatewayExchangeAttributes.AUTHENTICATED_TENANT_ID
                                : GatewayExchangeAttributes.SELECTED_TENANT_ID, validTenantId);
                    }
                    ServerHttpRequest request = exchange.getRequest().mutate()
                            .headers(headers -> {
                                headers.remove(ChaosHeaders.TENANT_ID);
                                if (validTenantId != null && !validTenantId.isBlank()) {
                                    headers.set(ChaosHeaders.TENANT_ID, validTenantId);
                                }
                            })
                            .build();
                    return chain.filter(exchange.mutate().request(request).build());
                });
    }

    /**
     * 返回过滤器执行顺序（先于 {@code AccessControlGatewayFilter} 执行，确保授权策略可感知已选定的租户）。
     */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 34;
    }

    /**
     * 读取客户端声明的租户：先读配置的租户请求头，再回退标准租户请求头（均读取剔除前的原始值）。
     */
    private String resolveRequestedTenantId(ServerWebExchange exchange) {
        String configuredHeader = properties.getTenant().getHeaderName();
        String tenantId = GatewayExchangeAttributes.clientHeader(exchange, configuredHeader);
        if ((tenantId == null || tenantId.isBlank()) && !ChaosHeaders.TENANT_ID.equalsIgnoreCase(configuredHeader)) {
            tenantId = GatewayExchangeAttributes.clientHeader(exchange, ChaosHeaders.TENANT_ID);
        }
        return tenantId == null ? "" : tenantId.trim();
    }

    private void publishMismatchAudit(ServerWebExchange exchange, String authenticatedTenantId, String requestedTenantId) {
        metrics.increment(ChaosMeterNames.TENANT_DENIED,
                ChaosMeterNames.TAG_SOURCE, "gateway",
                ChaosMeterNames.TAG_REASON, "mismatch");
        auditEventPublisher.publish(AuditSupport.event(AuditAction.GATEWAY_TENANT_DENIED, AuditOutcome.DENIED)
                .traceId(GatewayExchangeAttributes.traceId(exchange))
                .tenantId(authenticatedTenantId)
                .principalId(GatewayExchangeAttributes.authenticatedUserId(exchange))
                .uri(exchange.getRequest().getURI().getPath())
                .ip(ClientIpResolver.resolve(exchange))
                .reason("tenant mismatch")
                .attributes(AuditSupport.attributes("requestedTenantId", requestedTenantId))
                .build());
    }

    private void publishSelectionDeniedAudit(ServerWebExchange exchange, String requestedTenantId) {
        metrics.increment(ChaosMeterNames.TENANT_DENIED,
                ChaosMeterNames.TAG_SOURCE, "gateway",
                ChaosMeterNames.TAG_REASON, "selection-denied");
        auditEventPublisher.publish(AuditSupport.event(AuditAction.GATEWAY_TENANT_DENIED, AuditOutcome.DENIED)
                .traceId(GatewayExchangeAttributes.traceId(exchange))
                .principalId(GatewayExchangeAttributes.authenticatedUserId(exchange))
                .uri(exchange.getRequest().getURI().getPath())
                .ip(ClientIpResolver.resolve(exchange))
                .reason("tenant selection not allowed for authenticated principal without tenant claim")
                .attributes(AuditSupport.attributes("requestedTenantId", requestedTenantId))
                .build());
    }

    private void publishDeniedAudit(ServerWebExchange exchange, TenantAccessDecision decision) {
        metrics.increment(ChaosMeterNames.TENANT_DENIED,
                ChaosMeterNames.TAG_SOURCE, "gateway",
                ChaosMeterNames.TAG_REASON, denialReason(decision));
        auditEventPublisher.publish(AuditSupport.event(AuditAction.GATEWAY_TENANT_DENIED, AuditOutcome.DENIED)
                .traceId(GatewayExchangeAttributes.traceId(exchange))
                .tenantId(decision.tenant().tenantId())
                .uri(exchange.getRequest().getURI().getPath())
                .ip(ClientIpResolver.resolve(exchange))
                .reason(decision.reason())
                .attributes(AuditSupport.attributes("tenantStatus", decision.tenant().status().name()))
                .build());
    }

    private static String denialReason(TenantAccessDecision decision) {
        String tenantId = decision.tenant().tenantId();
        if (tenantId == null || tenantId.isBlank()) {
            return "missing";
        }
        return decision.tenant().status() == null
                ? "unknown"
                : decision.tenant().status().name().toLowerCase(Locale.ROOT);
    }
}
