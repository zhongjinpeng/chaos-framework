package com.chaos.web.reactive.security;

import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.security.api.auth.ChaosJwtClaims;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.security.api.token.JwtTokenIds;
import com.chaos.trace.log.MdcKeys;
import com.chaos.trace.log.MdcSupport;
import com.chaos.web.reactive.client.RelayedBearerToken;
import com.chaos.web.reactive.filter.ReactiveErrorResponseWriter;
import com.chaos.web.reactive.filter.ReactiveRequestContext;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2TokenIntrospectionClaimNames;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.ReactiveOpaqueTokenIntrospector;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import reactor.util.context.Context;

/**
 * WebFlux 响应式资源服务器 Bearer 令牌认证过滤器。
 *
 * <p>支持两种认证模式：</p>
 * <ul>
 *     <li><b>JWT 模式</b>：通过 {@link ReactiveJwtDecoder} 完成签名与时间窗口/受众校验，并通过
 *     {@link JwtRevocationService} 检查令牌黑名单撤销状态；</li>
 *     <li><b>Opaque 模式</b>：通过 {@link ReactiveOpaqueTokenIntrospector} 执行内省校验（内省端点异常返回 503，
 *     无效令牌返回 401），内省（含本地缓存命中）成功后同样按 {@code jti}（缺失时取 token 摘要）检查
 *     {@link JwtRevocationService} 黑名单，命中时返回 401 并从 {@link ReactiveCachingOpaqueTokenIntrospector}
 *     本地缓存中剔除。</li>
 * </ul>
 *
 * <p>认证通过后构造 {@link LoginUser}，更新 {@link ServerWebExchange} 属性及 Reactor {@code Context} 中的
 * {@link RequestContextSnapshot}（{@code userId}、{@code tenantId}）并挂载 {@link LoginUser}，同时桥接至 SLF4J MDC；
 * 认证失败时返回统一 {@code ApiResultJson} 401 响应并上报 {@link ChaosMeterNames#SECURITY_AUTH_FAILED} /
 * {@link ChaosMeterNames#SECURITY_TOKEN_REVOKED}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ReactiveBearerAuthenticationWebFilter implements WebFilter, Ordered {

    /**
     * 位于 {@code ReactiveTraceWebFilter}（{@code +2}）、{@code ReactiveRateLimitWebFilter}（{@code +10}）之后，
     * 并在 {@code ReactiveTenantAccessWebFilter}（{@code +15}）与 {@code ReactiveIdempotentWebFilter}（{@code +20}）之前执行。
     */
    public static final int FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 12;

    private static final String BEARER_PREFIX = "Bearer ";

    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    private static final Logger log = LoggerFactory.getLogger(ReactiveBearerAuthenticationWebFilter.class);

    private final ReactiveResourceServerSettings properties;

    private final ReactiveJwtDecoder jwtDecoder;

    private final JwtRevocationService jwtRevocationService;

    private final ReactiveOpaqueTokenIntrospector opaqueTokenIntrospector;

    private final ChaosMetrics metrics;

    private final Scheduler revocationScheduler;

    /**
     * 创建响应式 Bearer 认证过滤器。
     *
     * @param properties 资源服务器认证参数（由 chaos.security.* 与 spring.security.oauth2.resourceserver.* 组装）
     * @param jwtDecoder 响应式 JWT 解码器（JWT 模式必填）
     * @param jwtRevocationService token 撤销黑名单服务（JWT 与 Opaque 模式共用），可为 {@code null}
     * @param opaqueTokenIntrospector 响应式 Opaque 令牌内省器（OPAQUE 模式必填）
     * @param metrics 治理指标端口，可为 {@code null}
     */
    public ReactiveBearerAuthenticationWebFilter(
            ReactiveResourceServerSettings properties,
            ReactiveJwtDecoder jwtDecoder,
            JwtRevocationService jwtRevocationService,
            ReactiveOpaqueTokenIntrospector opaqueTokenIntrospector,
            ChaosMetrics metrics) {
        this(
                properties,
                jwtDecoder,
                jwtRevocationService,
                opaqueTokenIntrospector,
                metrics,
                Schedulers.boundedElastic());
    }

    /**
     * 创建响应式 Bearer 认证过滤器（支持测试注入自定义调度器）。
     *
     * @param properties 资源服务器认证参数（由 chaos.security.* 与 spring.security.oauth2.resourceserver.* 组装）
     * @param jwtDecoder 响应式 JWT 解码器
     * @param jwtRevocationService JWT 撤销黑名单服务
     * @param opaqueTokenIntrospector 响应式 Opaque 令牌内省器
     * @param metrics 治理指标端口
     * @param revocationScheduler 执行撤销查询的调度器
     */
    public ReactiveBearerAuthenticationWebFilter(
            ReactiveResourceServerSettings properties,
            ReactiveJwtDecoder jwtDecoder,
            JwtRevocationService jwtRevocationService,
            ReactiveOpaqueTokenIntrospector opaqueTokenIntrospector,
            ChaosMetrics metrics,
            Scheduler revocationScheduler) {
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.jwtDecoder = jwtDecoder;
        this.jwtRevocationService = jwtRevocationService;
        this.opaqueTokenIntrospector = opaqueTokenIntrospector;
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
        this.revocationScheduler = Objects.requireNonNull(revocationScheduler, "revocationScheduler must not be null");
    }

    @Override
    public int getOrder() {
        return FILTER_ORDER;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        ReactiveResourceServerSettings security = properties;
        if (!security.isEnabled() || HttpMethod.OPTIONS.equals(exchange.getRequest().getMethod())) {
            return chain.filter(exchange);
        }
        if (ReactiveSecurityContext.fromExchange(exchange).isPresent()
                || Boolean.TRUE.equals(exchange.getAttribute(ReactiveRequestContext.PRE_AUTHENTICATED_ATTRIBUTE))) {
            // 已由前置过滤器（开放 API 签名、SSE 票据）完成认证；这些属性只能由服务端代码写入
            return chain.filter(exchange);
        }
        String authorization = exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        boolean hasBearer = authorization != null && authorization.startsWith(BEARER_PREFIX);
        if (!hasBearer) {
            if (isPermittedPath(exchange, security)) {
                return chain.filter(exchange);
            }
            exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            return unauthorized(exchange, "missing-token");
        }
        String rawToken = authorization.substring(BEARER_PREFIX.length()).trim();
        if (rawToken.isEmpty()) {
            exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE,
                    "Bearer error=\"invalid_token\", error_description=\"empty bearer token\"");
            return unauthorized(exchange, "missing-token");
        }
        if (security.getTokenType() == ReactiveResourceServerSettings.TokenType.OPAQUE) {
            return authenticateOpaqueToken(exchange, chain, rawToken);
        }
        return authenticateJwt(exchange, chain, rawToken, security.getJwt());
    }

    private Mono<Void> authenticateJwt(
            ServerWebExchange exchange,
            WebFilterChain chain,
            String rawToken,
            ReactiveResourceServerSettings.Jwt jwtConfig) {
        if (jwtDecoder == null) {
            return unauthorized(exchange, "no-decoder");
        }
        return jwtDecoder.decode(rawToken)
                .flatMap(jwt -> checkRevocation(exchange, jwt, jwtConfig))
                // 只有令牌本身无效（BadJwtException：格式、签名、过期等）才返回 401；JWKS 拉取失败、超时等其他
                // JwtException 属于基础设施故障，返回 503，避免授权服务器抖动时把所有用户“踢下线”（与网关一致）。
                .onErrorResume(BadJwtException.class, ex -> {
                    exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE,
                            "Bearer error=\"invalid_token\"");
                    return unauthorized(exchange, "invalid-token").then(Mono.empty());
                })
                .onErrorResume(JwtException.class, ex -> {
                    log.warn("Reactive JWT authentication unavailable: {}", ex.toString());
                    metrics.increment(
                            ChaosMeterNames.SECURITY_AUTH_FAILED,
                            ChaosMeterNames.TAG_SOURCE, "resource-server",
                            ChaosMeterNames.TAG_REASON, "auth-unavailable");
                    return ReactiveErrorResponseWriter.write(
                                    exchange, HttpStatus.SERVICE_UNAVAILABLE, CommonErrorCode.SERVICE_UNAVAILABLE)
                            .then(Mono.empty());
                })
                .onErrorResume(RevokedTokenSignal.class, sig -> {
                    exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE,
                            "Bearer error=\"invalid_token\", error_description=\"token revoked\"");
                    return unauthorized(exchange, "revoked-token").then(Mono.empty());
                })
                .onErrorResume(RevocationUnavailableSignal.class, sig ->
                        ReactiveErrorResponseWriter.write(
                                        exchange, HttpStatus.SERVICE_UNAVAILABLE, CommonErrorCode.SERVICE_UNAVAILABLE)
                                .then(Mono.empty()))
                .flatMap(jwt -> {
                    String serviceClient = serviceClientId(jwt);
                    if (serviceClient != null) {
                        return proceedAsService(exchange, chain, serviceClient, jwt, rawToken);
                    }
                    LoginUser loginUser = toLoginUserFromJwt(jwt);
                    if (loginUser.userId() == null || loginUser.userId().isBlank()) {
                        return unauthorized(exchange, "invalid-token");
                    }
                    return proceedAuthenticated(exchange, chain, loginUser, rawToken);
                });
    }

    /**
     * 不带终端用户的 {@code client_credentials} 服务令牌返回调用方客户端标识，否则返回 {@code null}。规则与 Servlet 端
     * {@code LoginUserJwtAuthenticationConverter} 一致。
     */
    private static String serviceClientId(Jwt jwt) {
        String grantType = firstNonBlank(jwt.getClaimAsString(ChaosJwtClaims.GRANT_TYPE),
                jwt.getClaimAsString("grant_type"));
        String explicitUserId = jwt.getClaimAsString(ChaosJwtClaims.USER_ID);
        if (!"client_credentials".equals(grantType) || (explicitUserId != null && !explicitUserId.isBlank())) {
            return null;
        }
        String clientId = firstNonBlank(jwt.getClaimAsString(ChaosJwtClaims.CLIENT_ID),
                jwt.getClaimAsString("client_id"), jwt.getSubject());
        return clientId.isBlank() ? null : clientId;
    }

    /**
     * 服务令牌：以调用方客户端身份认证，但不覆盖请求上下文里的租户与用户。
     *
     * <p>与 Servlet 端一致：上下文中的租户和用户只来自可信代理透传的请求头（{@code ReactiveTraceWebFilter} 已按
     * {@code chaos.web.forwarding.*} 校验来源），令牌里没有的身份不会被清空，也不会把客户端标识当作用户写入审计。</p>
     */
    private Mono<Void> proceedAsService(
            ServerWebExchange exchange,
            WebFilterChain chain,
            String clientId,
            Jwt jwt,
            String rawToken) {
        RequestContextSnapshot base = ReactiveRequestContext.fromExchange(exchange);
        if (base == null) {
            base = RequestContextSnapshot.empty();
        }
        RequestContextSnapshot updated = base;
        Map<String, Object> claims = jwt.getClaims();
        LoginUser service = new LoginUser(
                clientId,
                clientId,
                updated.tenantId(),
                ChaosJwtClaims.asStringSet(claims.get(ChaosJwtClaims.ROLES)),
                ChaosJwtClaims.asStringSet(claims.get(ChaosJwtClaims.PERMISSIONS)));
        return continueAuthenticated(exchange, chain, service, updated, rawToken);
    }

    private Mono<Jwt> checkRevocation(
            ServerWebExchange exchange,
            Jwt jwt,
            ReactiveResourceServerSettings.Jwt jwtConfig) {
        if (!jwtConfig.isRevocationCheckEnabled() || jwtRevocationService == null) {
            return Mono.just(jwt);
        }
        String tokenId = JwtTokenIds.resolve(jwt.getId(), jwt.getTokenValue());
        return revocationCheck(tokenId, jwtConfig, null).thenReturn(jwt);
    }

    /**
     * Opaque token 撤销检查：按内省属性 {@code jti}（缺失时取 token 摘要）查询黑名单，命中时剔除本地内省缓存。
     *
     * <p>与 JWT 模式共用 {@code chaos.security.token.jwt.revocation-check-enabled} /
     * {@code revocation-fail-open} 开关，标识规则与授权服务器写入黑名单、servlet 资源服务器和网关保持一致。</p>
     */
    private Mono<OAuth2AuthenticatedPrincipal> checkOpaqueRevocation(
            String rawToken,
            OAuth2AuthenticatedPrincipal principal) {
        ReactiveResourceServerSettings.Jwt jwtConfig = properties.getJwt();
        if (!jwtConfig.isRevocationCheckEnabled() || jwtRevocationService == null) {
            return Mono.just(principal);
        }
        String tokenId = JwtTokenIds.resolveFromClaims(principal.getAttributes(), rawToken);
        Runnable evictCache = opaqueTokenIntrospector instanceof ReactiveCachingOpaqueTokenIntrospector caching
                ? () -> caching.evict(rawToken)
                : null;
        return revocationCheck(tokenId, jwtConfig, evictCache).thenReturn(principal);
    }

    /**
     * 查询撤销黑名单：命中时以 {@link RevokedTokenSignal} 结束，黑名单不可用且 fail-closed 时以
     * {@link RevocationUnavailableSignal} 结束，否则正常完成。
     */
    private Mono<Void> revocationCheck(
            String tokenId,
            ReactiveResourceServerSettings.Jwt jwtConfig,
            Runnable onRevoked) {
        return Mono.fromCallable(() -> jwtRevocationService.isRevoked(tokenId))
                .subscribeOn(revocationScheduler)
                .onErrorResume(ex -> {
                    if (jwtConfig.isRevocationFailOpen()) {
                        log.warn("Reactive token revocation check failed, fail-open enabled: {}", ex.toString());
                        return Mono.just(false);
                    }
                    log.error("Reactive token revocation check failed, rejecting request (fail-closed)", ex);
                    return Mono.error(RevocationUnavailableSignal.INSTANCE);
                })
                .flatMap(revoked -> {
                    if (Boolean.TRUE.equals(revoked)) {
                        if (onRevoked != null) {
                            onRevoked.run();
                        }
                        metrics.increment(ChaosMeterNames.SECURITY_TOKEN_REVOKED,
                                ChaosMeterNames.TAG_SOURCE, "resource-server");
                        return Mono.error(RevokedTokenSignal.INSTANCE);
                    }
                    return Mono.empty();
                })
                .then();
    }

    private Mono<Void> authenticateOpaqueToken(
            ServerWebExchange exchange,
            WebFilterChain chain,
            String rawToken) {
        if (opaqueTokenIntrospector == null) {
            return unauthorized(exchange, "no-introspector");
        }
        return opaqueTokenIntrospector.introspect(rawToken)
                .onErrorResume(BadOpaqueTokenException.class, ex -> {
                    exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE,
                            "Bearer error=\"invalid_token\"");
                    return unauthorized(exchange, "invalid-token").then(Mono.empty());
                })
                .onErrorResume(ex -> {
                    log.warn("Reactive opaque token introspection unavailable: {}", ex.toString());
                    return ReactiveErrorResponseWriter.write(
                                    exchange, HttpStatus.SERVICE_UNAVAILABLE, CommonErrorCode.SERVICE_UNAVAILABLE)
                            .then(Mono.empty());
                })
                .flatMap(principal -> checkOpaqueRevocation(rawToken, principal))
                .onErrorResume(RevokedTokenSignal.class, sig -> {
                    exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE,
                            "Bearer error=\"invalid_token\", error_description=\"token revoked\"");
                    return unauthorized(exchange, "revoked-token").then(Mono.empty());
                })
                .onErrorResume(RevocationUnavailableSignal.class, sig ->
                        ReactiveErrorResponseWriter.write(
                                        exchange, HttpStatus.SERVICE_UNAVAILABLE, CommonErrorCode.SERVICE_UNAVAILABLE)
                                .then(Mono.empty()))
                .flatMap(principal -> {
                    LoginUser loginUser = toLoginUserFromOpaque(principal);
                    if (loginUser.userId() == null || loginUser.userId().isBlank()) {
                        return unauthorized(exchange, "invalid-token");
                    }
                    return proceedAuthenticated(exchange, chain, loginUser, rawToken);
                });
    }

    private Mono<Void> proceedAuthenticated(
            ServerWebExchange exchange,
            WebFilterChain chain,
            LoginUser loginUser,
            String rawToken) {
        RequestContextSnapshot base = ReactiveRequestContext.fromExchange(exchange);
        if (base == null) {
            base = RequestContextSnapshot.empty();
        }
        RequestContextSnapshot updated = base
                .withUserId(loginUser.userId())
                .withTenantId(loginUser.tenantId());
        LoginUser normalizedUser = new LoginUser(
                updated.userId(),
                firstNonBlank(loginUser.username(), updated.userId()),
                updated.tenantId(),
                loginUser.roles(),
                loginUser.permissions());
        if (normalizedUser.userId().isBlank()) {
            return unauthorized(exchange, "invalid-token");
        }
        return continueAuthenticated(exchange, chain, normalizedUser, updated, rawToken);
    }

    /**
     * 以已认证用户继续执行：写入交换属性、Reactor Context 与 MDC。
     *
     * @param rawToken 可供出站透传的令牌；非 Bearer 认证时为 {@code null}
     */
    static Mono<Void> continueAuthenticated(
            ServerWebExchange exchange,
            WebFilterChain chain,
            LoginUser normalizedUser,
            RequestContextSnapshot updated,
            String rawToken) {
        ReactiveRequestContext.putInExchange(exchange, updated);
        exchange.getAttributes().put(ReactiveSecurityContext.LOGIN_USER_ATTRIBUTE, normalizedUser);

        Mono<Void> pipeline = Mono.defer(() -> {
                    MdcSupport.putIfNotBlank(MdcKeys.USER_ID, updated.userId());
                    MdcSupport.putIfNotBlank(MdcKeys.TENANT_ID, updated.tenantId());
                    return chain.filter(exchange);
                })
                .doOnEach(signal -> {
                    if (!signal.isOnComplete() && !signal.isOnError() && !signal.isOnNext()) {
                        return;
                    }
                    MdcSupport.putIfNotBlank(MdcKeys.USER_ID, updated.userId());
                    MdcSupport.putIfNotBlank(MdcKeys.TENANT_ID, updated.tenantId());
                })
                .doFinally(signalType -> {
                    org.slf4j.MDC.remove(MdcKeys.USER_ID);
                    org.slf4j.MDC.remove(MdcKeys.TENANT_ID);
                })
                .contextWrite(ctx -> {
                    Context authenticated = ctx
                            .put(LoginUser.class, normalizedUser)
                            .put(RequestContextSnapshot.class, updated);
                    return rawToken == null
                            ? authenticated
                            : authenticated.put(RelayedBearerToken.class, new RelayedBearerToken(rawToken));
                });

        return new Mono<>() {
            @Override
            public void subscribe(reactor.core.CoreSubscriber<? super Void> actual) {
                Map<String, String> previous = MdcSupport.copy();
                MdcSupport.putIfNotBlank(MdcKeys.USER_ID, updated.userId());
                MdcSupport.putIfNotBlank(MdcKeys.TENANT_ID, updated.tenantId());
                try {
                    pipeline.subscribe(actual);
                } finally {
                    MdcSupport.restore(previous);
                }
            }
        };
    }

    private Mono<Void> unauthorized(ServerWebExchange exchange, String reason) {
        metrics.increment(
                ChaosMeterNames.SECURITY_AUTH_FAILED,
                ChaosMeterNames.TAG_SOURCE, "resource-server",
                ChaosMeterNames.TAG_REASON, reason);
        return ReactiveErrorResponseWriter.write(exchange, HttpStatus.UNAUTHORIZED, CommonErrorCode.UNAUTHORIZED);
    }

    private static boolean isPermittedPath(
            ServerWebExchange exchange,
            ReactiveResourceServerSettings security) {
        String rawUri = exchange.getRequest().getURI().getRawPath();
        if (rawUri == null || rawUri.indexOf(';') >= 0 || rawUri.indexOf('\\') >= 0) {
            return false;
        }
        String lowerRaw = rawUri.toLowerCase(Locale.ROOT);
        if (lowerRaw.contains("..") || lowerRaw.contains("%2e") || lowerRaw.contains("%2f")
                || lowerRaw.contains("%5c") || lowerRaw.contains("%25") || lowerRaw.contains("%3b")
                || lowerRaw.contains("%00")) {
            return false;
        }
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        if (path.isEmpty() || path.contains("//")) {
            return false;
        }
        for (String segment : path.split("/", -1)) {
            if (".".equals(segment) || "..".equals(segment)) {
                return false;
            }
        }
        for (String pattern : security.getPermitAll()) {
            if (pattern != null && !pattern.isBlank() && PATH_MATCHER.match(pattern.trim(), path)) {
                return true;
            }
        }
        return false;
    }

    private static LoginUser toLoginUserFromJwt(Jwt jwt) {
        Map<String, Object> claims = jwt.getClaims();
        Set<String> roles = ChaosJwtClaims.asStringSet(claims.get(ChaosJwtClaims.ROLES));
        Set<String> permissions = ChaosJwtClaims.asStringSet(claims.get(ChaosJwtClaims.PERMISSIONS));
        String userId = firstNonBlank(jwt.getClaimAsString(ChaosJwtClaims.USER_ID), jwt.getSubject());
        String username = firstNonBlank(
                jwt.getClaimAsString(ChaosJwtClaims.USERNAME),
                jwt.getClaimAsString(ChaosJwtClaims.PREFERRED_USERNAME),
                userId);
        String tenantId = jwt.getClaimAsString(ChaosJwtClaims.TENANT_ID);
        return new LoginUser(userId, username, tenantId == null ? "" : tenantId, roles, permissions);
    }

    private static LoginUser toLoginUserFromOpaque(OAuth2AuthenticatedPrincipal principal) {
        Map<String, Object> attributes = principal.getAttributes();
        Set<String> roles = ChaosJwtClaims.asStringSet(attributes.get(ChaosJwtClaims.ROLES));
        Set<String> permissions = ChaosJwtClaims.asStringSet(attributes.get(ChaosJwtClaims.PERMISSIONS));
        String userId = firstNonBlank(
                stringClaim(attributes.get(ChaosJwtClaims.USER_ID)),
                stringClaim(attributes.get(OAuth2TokenIntrospectionClaimNames.SUB)));
        String username = firstNonBlank(
                stringClaim(attributes.get(ChaosJwtClaims.USERNAME)),
                stringClaim(attributes.get(ChaosJwtClaims.PREFERRED_USERNAME)),
                stringClaim(attributes.get(OAuth2TokenIntrospectionClaimNames.USERNAME)),
                userId);
        String tenantId = stringClaim(attributes.get(ChaosJwtClaims.TENANT_ID));
        return new LoginUser(userId, username, tenantId, roles, permissions);
    }

    private static String stringClaim(Object value) {
        return value == null ? "" : value.toString();
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return "";
    }

    private static final class RevokedTokenSignal extends RuntimeException {
        static final RevokedTokenSignal INSTANCE = new RevokedTokenSignal();

        private RevokedTokenSignal() {
            super(null, null, false, false);
        }
    }

    private static final class RevocationUnavailableSignal extends RuntimeException {
        static final RevocationUnavailableSignal INSTANCE = new RevocationUnavailableSignal();

        private RevocationUnavailableSignal() {
            super(null, null, false, false);
        }
    }
}
