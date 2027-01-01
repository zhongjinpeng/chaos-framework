package com.chaos.gateway.filter;

import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.AuditOutcome;
import com.chaos.audit.AuditSupport;
import com.chaos.audit.NoopAuditEventPublisher;
import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.gateway.config.ChaosGatewayProperties;
import com.chaos.gateway.config.GatewaySharedSettings;
import com.chaos.gateway.security.CachingReactiveOpaqueTokenIntrospector;
import com.chaos.security.api.auth.ChaosJwtClaims;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.security.api.token.JwtTokenIds;
import com.chaos.trace.RequestTiming;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.ReactiveOpaqueTokenIntrospector;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Gateway opaque/reference token 鉴权过滤器。
 *
 * <p>该过滤器通过授权服务器 introspection 端点校验 Redis/reference token，并把用户和租户 claim
 * 透传给后端服务。</p>
 *
 * <p>错误分级：token 无效（{@link BadOpaqueTokenException}）返回 401；授权服务器超时、宕机等基础设施故障
 * 返回 503，避免把服务端故障伪装成"登录失效"导致客户端清空登录态。</p>
 *
 * <p>撤销检查：introspection（含本地缓存命中）成功后，按 {@code jti}（缺失时取 token 摘要）查询
 * {@link JwtRevocationService} 黑名单，授权服务器退出登录、互踢、撤销端点写入的 token 立即返回 401，并从
 * {@link CachingReactiveOpaqueTokenIntrospector} 本地缓存中剔除；开关与故障策略复用
 * {@code chaos.security.token.jwt.revocation-check-enabled} / {@code chaos.security.token.jwt.revocation-fail-open}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class OpaqueTokenAuthenticationGatewayFilter implements GlobalFilter, Ordered {

    private static final Logger LOGGER = LoggerFactory.getLogger(OpaqueTokenAuthenticationGatewayFilter.class);

    private final ChaosGatewayProperties properties;

    private final ReactiveOpaqueTokenIntrospector opaqueTokenIntrospector;

    private final AuditEventPublisher auditEventPublisher;

    private final ChaosMetrics metrics;

    private final boolean opaqueTokenEnabled;

    private final JwtRevocationService revocationService;

    /**
     * 创建 opaque token 鉴权过滤器。
     */
    public OpaqueTokenAuthenticationGatewayFilter(
            ChaosGatewayProperties properties,
            ReactiveOpaqueTokenIntrospector opaqueTokenIntrospector) {
        this(properties, opaqueTokenIntrospector, new NoopAuditEventPublisher());
    }

    /**
     * 创建 opaque token 鉴权过滤器。
     */
    public OpaqueTokenAuthenticationGatewayFilter(
            ChaosGatewayProperties properties,
            ReactiveOpaqueTokenIntrospector opaqueTokenIntrospector,
            AuditEventPublisher auditEventPublisher) {
        this(
                properties,
                opaqueTokenIntrospector,
                auditEventPublisher,
                null,
                properties.shared().getTokenType() == GatewaySharedSettings.TokenType.OPAQUE
        );
    }

    /**
     * 创建 opaque token 鉴权过滤器，并由自动装配传入统一资源服务器 token 模式。
     */
    public OpaqueTokenAuthenticationGatewayFilter(
            ChaosGatewayProperties properties,
            ReactiveOpaqueTokenIntrospector opaqueTokenIntrospector,
            AuditEventPublisher auditEventPublisher,
            boolean opaqueTokenEnabled) {
        this(properties, opaqueTokenIntrospector, auditEventPublisher, null, opaqueTokenEnabled);
    }

    /**
     * 创建支持治理指标上报的 opaque token 鉴权过滤器。
     *
     * @param properties 网关配置属性
     * @param opaqueTokenIntrospector 响应式令牌自省器
     * @param auditEventPublisher 审计事件发布器
     * @param metrics 治理指标端口，可为 {@code null}
     * @param opaqueTokenEnabled 是否启用 opaque token 鉴权模式
     */
    public OpaqueTokenAuthenticationGatewayFilter(
            ChaosGatewayProperties properties,
            ReactiveOpaqueTokenIntrospector opaqueTokenIntrospector,
            AuditEventPublisher auditEventPublisher,
            ChaosMetrics metrics,
            boolean opaqueTokenEnabled) {
        this(properties, opaqueTokenIntrospector, auditEventPublisher, metrics, opaqueTokenEnabled, null);
    }

    /**
     * 创建带撤销黑名单检查的 opaque token 鉴权过滤器。
     *
     * @param properties 网关配置属性
     * @param opaqueTokenIntrospector 响应式令牌自省器
     * @param auditEventPublisher 审计事件发布器
     * @param metrics 治理指标端口，可为 {@code null}
     * @param opaqueTokenEnabled 是否启用 opaque token 鉴权模式
     * @param revocationService token 撤销服务，可为 {@code null}（不检查黑名单）
     */
    public OpaqueTokenAuthenticationGatewayFilter(
            ChaosGatewayProperties properties,
            ReactiveOpaqueTokenIntrospector opaqueTokenIntrospector,
            AuditEventPublisher auditEventPublisher,
            ChaosMetrics metrics,
            boolean opaqueTokenEnabled,
            JwtRevocationService revocationService) {
        this.revocationService = revocationService;
        this.properties = Objects.requireNonNull(properties);
        this.opaqueTokenIntrospector = opaqueTokenIntrospector;
        this.auditEventPublisher = Objects.requireNonNull(auditEventPublisher);
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
        this.opaqueTokenEnabled = opaqueTokenEnabled;
    }

    /**
     * 校验非白名单请求是否携带可 introspect 的 Bearer token。
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (!properties.shared().isAuthEnabled()
                || !opaqueTokenEnabled
                || GatewayWhitelistMatcher.isWhitelisted(exchange, properties)) {
            return chain.filter(exchange);
        }
        String token = BearerTokens.resolve(exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION));
        if (token == null) {
            return unauthorized(exchange, "missing bearer token", "missing-token");
        }
        if (opaqueTokenIntrospector == null) {
            return unauthorized(exchange, "opaque token introspector is missing", "no-introspector");
        }
        RequestTiming timing = exchange.getAttribute(RequestTiming.ATTRIBUTE_NAME);
        Mono<OAuth2AuthenticatedPrincipal> introspection = GatewayRequestTimingSupport.time(
                opaqueTokenIntrospector.introspect(token), timing, "auth");
        return introspection
                .onErrorResume(ex -> {
                    if (ex instanceof BadOpaqueTokenException) {
                        return unauthorized(exchange, ex.getMessage(), "invalid-token").then(Mono.empty());
                    }
                    LOGGER.warn("Opaque token introspection unavailable: {}", ex.toString());
                    return GatewayErrorResponseWriter.serviceUnavailable(exchange).then(Mono.empty());
                })
                .flatMap(principal -> checkRevocation(exchange, token, principal))
                .flatMap(principal -> forwardAuthenticated(exchange, principal, chain));
    }

    /**
     * 查询撤销黑名单：命中返回 401 并剔除本地缓存；黑名单不可用时按 fail-open / fail-closed 处理。
     */
    private Mono<OAuth2AuthenticatedPrincipal> checkRevocation(
            ServerWebExchange exchange,
            String token,
            OAuth2AuthenticatedPrincipal principal) {
        if (revocationService == null || !properties.shared().getJwt().isRevocationCheckEnabled()) {
            return Mono.just(principal);
        }
        String tokenId = JwtTokenIds.resolveFromClaims(principal.getAttributes(), token);
        return Mono.fromCallable(() -> revocationService.isRevoked(tokenId))
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorResume(ex -> {
                    if (properties.shared().getJwt().isRevocationFailOpen()) {
                        LOGGER.warn("Gateway opaque token revocation check failed, fail-open enabled: {}", ex.toString());
                        metrics.increment(ChaosMeterNames.SECURITY_AUTH_FAILED,
                                ChaosMeterNames.TAG_SOURCE, "gateway",
                                ChaosMeterNames.TAG_REASON, "revocation-error-fail-open");
                        return Mono.just(false);
                    }
                    LOGGER.warn("Gateway opaque token revocation check failed, rejecting request with 503 (fail-closed): {}",
                            ex.toString());
                    metrics.increment(ChaosMeterNames.SECURITY_AUTH_FAILED,
                            ChaosMeterNames.TAG_SOURCE, "gateway",
                            ChaosMeterNames.TAG_REASON, "revocation-unavailable");
                    return GatewayErrorResponseWriter.serviceUnavailable(exchange).then(Mono.empty());
                })
                .flatMap(revoked -> {
                    if (!Boolean.TRUE.equals(revoked)) {
                        return Mono.just(principal);
                    }
                    if (opaqueTokenIntrospector instanceof CachingReactiveOpaqueTokenIntrospector caching) {
                        caching.evict(token);
                    }
                    metrics.increment(ChaosMeterNames.SECURITY_TOKEN_REVOKED, ChaosMeterNames.TAG_SOURCE, "gateway");
                    return unauthorized(exchange, "access token has been revoked", "token-revoked").then(Mono.empty());
                });
    }

    /**
     * 返回过滤器执行顺序。
     */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 30;
    }

    /**
     * 以 introspection 结果为准重写身份请求头，claim 缺失时不保留任何客户端同名请求头。
     */
    private Mono<Void> forwardAuthenticated(
            ServerWebExchange exchange,
            OAuth2AuthenticatedPrincipal principal,
            GatewayFilterChain chain) {
        String userId = claim(principal, ChaosJwtClaims.USER_ID);
        String tenantId = claim(principal, ChaosJwtClaims.TENANT_ID);
        GatewayExchangeAttributes.markAuthenticated(exchange);
        if (!userId.isBlank()) {
            exchange.getAttributes().put(GatewayExchangeAttributes.AUTHENTICATED_USER_ID, userId);
        }
        if (!tenantId.isBlank()) {
            exchange.getAttributes().put(GatewayExchangeAttributes.AUTHENTICATED_TENANT_ID, tenantId);
        }
        String clientId = claim(principal, ChaosJwtClaims.CLIENT_ID);
        if (!clientId.isBlank()) {
            exchange.getAttributes().put(GatewayExchangeAttributes.AUTHENTICATED_CLIENT_ID, clientId);
        }
        GatewayExchangeAttributes.putAuthenticatedAuthorities(
                exchange,
                ChaosJwtClaims.asStringSet(principal.getAttributes().get(ChaosJwtClaims.ROLES)),
                ChaosJwtClaims.asStringSet(principal.getAttributes().get(ChaosJwtClaims.PERMISSIONS)));
        return chain.filter(exchange.mutate()
                .request(builder -> builder.headers(headers -> {
                    headers.remove(ChaosHeaders.USER_ID);
                    headers.remove(ChaosHeaders.TENANT_ID);
                    if (!userId.isBlank()) {
                        headers.set(ChaosHeaders.USER_ID, userId);
                    }
                    if (!tenantId.isBlank()) {
                        headers.set(ChaosHeaders.TENANT_ID, tenantId);
                    }
                }))
                .build());
    }

    private Mono<Void> unauthorized(ServerWebExchange exchange, String reason, String metricReason) {
        metrics.increment(ChaosMeterNames.SECURITY_AUTH_FAILED,
                ChaosMeterNames.TAG_SOURCE, "gateway",
                ChaosMeterNames.TAG_REASON, metricReason);
        auditEventPublisher.publish(AuditSupport.event(AuditAction.GATEWAY_AUTH_DENIED, AuditOutcome.DENIED)
                .traceId(GatewayExchangeAttributes.traceId(exchange))
                .uri(exchange.getRequest().getURI().getPath())
                .ip(ClientIpResolver.resolve(exchange))
                .reason(reason)
                .build());
        return GatewayErrorResponseWriter.unauthorized(exchange);
    }

    private String claim(OAuth2AuthenticatedPrincipal principal, String claimName) {
        Object value = principal.getAttributes().get(claimName);
        return value == null ? "" : value.toString();
    }
}
