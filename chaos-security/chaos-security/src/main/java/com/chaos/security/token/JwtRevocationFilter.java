package com.chaos.security.token;

import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.AuditOutcome;
import com.chaos.audit.AuditSupport;
import com.chaos.core.context.RequestContext;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.core.result.ApiResultJson;
import com.chaos.security.api.auth.ChaosJwtClaims;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.security.api.token.JwtTokenIds;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * access token 撤销检查过滤器（JWT 与 opaque token）。
 *
 * <p>JWT 按 {@code jti}（缺失时取 token 摘要）查询 {@link JwtRevocationService} 黑名单；opaque token 按
 * introspection 结果中的 {@code jti}（缺失时取 token 摘要）查询同一黑名单——授权服务器退出登录、互踢、
 * 撤销端点会把 access token 写入该黑名单，因此本地 introspection 缓存（默认 30 秒）命中期间被撤销的 token
 * 也能立即拒绝。命中黑名单的 opaque token 同时从本地 introspection 缓存中剔除。</p>
 *
 * <p>被撤销的 token 返回 401、上报 {@link ChaosMeterNames#SECURITY_TOKEN_REVOKED} 指标并发布审计事件，
 * 同时输出与 {@code Result} 结构一致的 JSON 错误体；撤销服务自身异常时按
 * {@code chaos.security.token.jwt.revocation-fail-open} 显式决定放行还是返回 503，
 * 避免异常直接抛出后由容器输出不一致的错误页。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class JwtRevocationFilter extends OncePerRequestFilter {

    private static final Logger LOGGER = LoggerFactory.getLogger(JwtRevocationFilter.class);

    private final JwtRevocationService revocationService;

    private final TokenRevocationPolicy policy;

    private final AuditEventPublisher auditEventPublisher;

    private final ChaosMetrics metrics;

    private final Consumer<String> revokedOpaqueTokenEvictor;

    /**
     * 创建 JWT 撤销检查过滤器。
     */
    public JwtRevocationFilter(JwtRevocationService revocationService, TokenRevocationPolicy policy) {
        this(revocationService, policy, null, null);
    }

    /**
     * 创建带审计事件与治理指标上报的 JWT 撤销检查过滤器。
     *
     * @param revocationService JWT 撤销服务
     * @param policy 撤销检查策略（{@code chaos.security.token.jwt.*}）
     * @param auditEventPublisher 审计事件发布器，可为 {@code null}
     * @param metrics 治理指标上报器，可为 {@code null}
     */
    public JwtRevocationFilter(
            JwtRevocationService revocationService,
            TokenRevocationPolicy policy,
            AuditEventPublisher auditEventPublisher,
            ChaosMetrics metrics) {
        this(revocationService, policy, auditEventPublisher, metrics, null);
    }

    /**
     * 创建同时检查 opaque token 并在命中黑名单时剔除本地 introspection 缓存的撤销检查过滤器。
     *
     * @param revocationService token 撤销服务
     * @param policy 撤销检查策略（{@code chaos.security.token.jwt.*}）
     * @param auditEventPublisher 审计事件发布器，可为 {@code null}
     * @param metrics 治理指标上报器，可为 {@code null}
     * @param revokedOpaqueTokenEvictor opaque token 命中黑名单时接收原始 token 并剔除本地缓存，可为 {@code null}
     */
    public JwtRevocationFilter(
            JwtRevocationService revocationService,
            TokenRevocationPolicy policy,
            AuditEventPublisher auditEventPublisher,
            ChaosMetrics metrics,
            Consumer<String> revokedOpaqueTokenEvictor) {
        this.revokedOpaqueTokenEvictor = revokedOpaqueTokenEvictor;
        this.revocationService = revocationService;
        this.policy = policy == null ? TokenRevocationPolicy.defaults() : policy;
        this.auditEventPublisher = auditEventPublisher;
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
    }

    /**
     * JWT 被撤销时直接返回 401。
     */
    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        if (!policy.checkEnabled()) {
            filterChain.doFilter(request, response);
            return;
        }
        RevocationTarget target = revocationTarget(SecurityContextHolder.getContext().getAuthentication());
        if (target != null) {
            boolean revoked;
            try {
                revoked = revocationService.isRevoked(target.tokenId());
            } catch (RuntimeException ex) {
                if (policy.failOpen()) {
                    LOGGER.warn("Token revocation check failed, fail-open enabled: {}", ex.toString());
                    filterChain.doFilter(request, response);
                    return;
                }
                LOGGER.error("Token revocation check failed, rejecting request (fail-closed)", ex);
                writeError(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, CommonErrorCode.SERVICE_UNAVAILABLE);
                return;
            }
            if (revoked) {
                if (target.opaque() && revokedOpaqueTokenEvictor != null) {
                    revokedOpaqueTokenEvictor.accept(target.tokenValue());
                }
                metrics.increment(
                        ChaosMeterNames.SECURITY_TOKEN_REVOKED,
                        ChaosMeterNames.TAG_SOURCE, "resource-server");
                publishRevokedAudit(request, target.claims());
                response.setHeader("WWW-Authenticate", "Bearer error=\"invalid_token\", error_description=\"token revoked\"");
                writeError(response, HttpServletResponse.SC_UNAUTHORIZED, CommonErrorCode.UNAUTHORIZED);
                return;
            }
        }
        filterChain.doFilter(request, response);
    }

    private static RevocationTarget revocationTarget(Authentication authentication) {
        if (authentication instanceof JwtAuthenticationToken token) {
            Jwt jwt = token.getToken();
            return new RevocationTarget(
                    JwtTokenIds.resolve(jwt.getId(), jwt.getTokenValue()), jwt.getTokenValue(), jwt.getClaims(), false);
        }
        if (authentication instanceof BearerTokenAuthentication bearer
                && bearer.getToken() != null
                && bearer.getToken().getTokenValue() != null
                && !bearer.getToken().getTokenValue().isBlank()) {
            Map<String, Object> attributes = bearer.getTokenAttributes() == null ? Map.of() : bearer.getTokenAttributes();
            String tokenValue = bearer.getToken().getTokenValue();
            return new RevocationTarget(
                    JwtTokenIds.resolveFromClaims(attributes, tokenValue), tokenValue, attributes, true);
        }
        return null;
    }

    private void publishRevokedAudit(HttpServletRequest request, Map<String, Object> claims) {
        if (auditEventPublisher == null) {
            return;
        }
        String principalId = firstNonBlank(
                claim(claims, ChaosJwtClaims.USER_ID),
                claim(claims, ChaosJwtClaims.CLIENT_ID),
                claim(claims, "sub"));
        String tenantId = claim(claims, ChaosJwtClaims.TENANT_ID);
        auditEventPublisher.publish(AuditSupport.event(AuditAction.AUTH_TOKEN_REVOKE, AuditOutcome.DENIED)
                .principalId(principalId)
                .tenantId(tenantId)
                .uri(request.getRequestURI() == null ? "" : request.getRequestURI())
                .reason("access token has been revoked")
                .attributes(Map.of("source", "resource-server"))
                .build());
    }

    private static String claim(Map<String, Object> claims, String name) {
        Object value = claims == null ? null : claims.get(name);
        return value == null ? "" : value.toString();
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private void writeError(HttpServletResponse response, int status, CommonErrorCode errorCode) throws IOException {
        SecurityContextHolder.clearContext();
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/json");
        // 与其他过滤器一致使用统一错误结构（含 traceId），不再手工拼接 JSON。
        response.getWriter().write(ApiResultJson.failure(errorCode, errorCode.message(),
                RequestContext.current().map(RequestContextSnapshot::traceId).orElse(null)));
    }

    /**
     * 一次撤销检查的目标令牌。
     */
    private record RevocationTarget(String tokenId, String tokenValue, Map<String, Object> claims, boolean opaque) {
    }
}
