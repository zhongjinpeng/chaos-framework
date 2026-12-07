package com.chaos.security.token;

import com.chaos.audit.AuditAction;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.AuditOutcome;
import com.chaos.audit.AuditSupport;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.security.api.auth.ChaosJwtClaims;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.security.api.token.JwtTokenIds;
import com.chaos.security.config.ChaosSecurityProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * JWT 撤销检查过滤器。
 *
 * <p>被撤销的 token 返回 401、上报 {@link ChaosMeterNames#SECURITY_TOKEN_REVOKED} 指标并发布审计事件，
 * 同时输出与 {@code Result} 结构一致的 JSON 错误体；撤销服务自身异常时按
 * {@code chaos.security.jwt.revocation-fail-open} 显式决定放行还是返回 503，
 * 避免异常直接抛出后由容器输出不一致的错误页。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class JwtRevocationFilter extends OncePerRequestFilter {

    private static final Logger LOGGER = LoggerFactory.getLogger(JwtRevocationFilter.class);

    private final JwtRevocationService revocationService;

    private final ChaosSecurityProperties properties;

    private final AuditEventPublisher auditEventPublisher;

    private final ChaosMetrics metrics;

    /**
     * 创建 JWT 撤销检查过滤器。
     */
    public JwtRevocationFilter(JwtRevocationService revocationService, ChaosSecurityProperties properties) {
        this(revocationService, properties, null, null);
    }

    /**
     * 创建带审计事件与治理指标上报的 JWT 撤销检查过滤器。
     *
     * @param revocationService JWT 撤销服务
     * @param properties 安全模块配置属性
     * @param auditEventPublisher 审计事件发布器，可为 {@code null}
     * @param metrics 治理指标上报器，可为 {@code null}
     */
    public JwtRevocationFilter(
            JwtRevocationService revocationService,
            ChaosSecurityProperties properties,
            AuditEventPublisher auditEventPublisher,
            ChaosMetrics metrics) {
        this.revocationService = revocationService;
        this.properties = properties;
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
        if (!properties.getJwt().isRevocationCheckEnabled()) {
            filterChain.doFilter(request, response);
            return;
        }
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken token) {
            Jwt jwt = token.getToken();
            boolean revoked;
            try {
                revoked = revocationService.isRevoked(
                        JwtTokenIds.resolve(jwt.getId(), jwt.getTokenValue()));
            } catch (RuntimeException ex) {
                if (properties.getJwt().isRevocationFailOpen()) {
                    LOGGER.warn("JWT revocation check failed, fail-open enabled: {}", ex.toString());
                    filterChain.doFilter(request, response);
                    return;
                }
                LOGGER.error("JWT revocation check failed, rejecting request (fail-closed)", ex);
                writeError(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, CommonErrorCode.SERVICE_UNAVAILABLE);
                return;
            }
            if (revoked) {
                metrics.increment(
                        ChaosMeterNames.SECURITY_TOKEN_REVOKED,
                        ChaosMeterNames.TAG_SOURCE, "resource-server");
                publishRevokedAudit(request, jwt);
                response.setHeader("WWW-Authenticate", "Bearer error=\"invalid_token\", error_description=\"token revoked\"");
                writeError(response, HttpServletResponse.SC_UNAUTHORIZED, CommonErrorCode.UNAUTHORIZED);
                return;
            }
        }
        filterChain.doFilter(request, response);
    }

    private void publishRevokedAudit(HttpServletRequest request, Jwt jwt) {
        if (auditEventPublisher == null) {
            return;
        }
        String principalId = firstNonBlank(
                jwt.getClaimAsString(ChaosJwtClaims.USER_ID),
                jwt.getClaimAsString(ChaosJwtClaims.CLIENT_ID),
                jwt.getSubject());
        String tenantId = jwt.getClaimAsString(ChaosJwtClaims.TENANT_ID);
        auditEventPublisher.publish(AuditSupport.event(AuditAction.AUTH_TOKEN_REVOKE, AuditOutcome.DENIED)
                .principalId(principalId == null ? "" : principalId)
                .tenantId(tenantId == null ? "" : tenantId)
                .uri(request.getRequestURI() == null ? "" : request.getRequestURI())
                .reason("jwt token has been revoked")
                .attributes(Map.of("source", "resource-server"))
                .build());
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
        response.getWriter().write("{\"code\":\"%s\",\"message\":\"%s\",\"data\":null,\"timestamp\":%d}"
                .formatted(errorCode.code(), errorCode.message(), Instant.now().toEpochMilli()));
    }
}
