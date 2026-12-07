package com.chaos.tenant.servlet;

import com.chaos.core.context.RequestContext;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.tenant.TenantContext;
import com.chaos.tenant.TenantDescriptor;
import com.chaos.tenant.access.RequireTenantAccess;
import com.chaos.tenant.access.TenantAccessAuthorizer;
import com.chaos.tenant.access.TenantAccessDeniedHandler;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Objects;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Enforces application-defined tenant access policies and plan feature quotas before invoking Spring MVC controllers.
 *
 * <p>The interceptor only checks the caller against the declared policy or feature quota. Row visibility,
 * cross-tenant reads and write ownership remain application and persistence responsibilities.
 *
 * @author Michael
 * @since 1.0.0
 */
public final class TenantPolicyAccessInterceptor implements HandlerInterceptor {

    private static final System.Logger LOG =
            System.getLogger(TenantPolicyAccessInterceptor.class.getName());

    private final TenantAccessAuthorizer authorizer;

    private final TenantAccessDeniedHandler deniedHandler;

    private final boolean enforce;

    private final ChaosMetrics metrics;

    /**
     * Creates a tenant policy interceptor.
     *
     * @param authorizer application policy decision service
     * @param deniedHandler application-specific denial exception factory
     * @param enforce whether rejected policies throw; {@code false} records a warning and allows
     *        the request for migration observation
     */
    public TenantPolicyAccessInterceptor(
            TenantAccessAuthorizer authorizer,
            TenantAccessDeniedHandler deniedHandler,
            boolean enforce) {
        this(authorizer, deniedHandler, enforce, null);
    }

    /**
     * Creates a tenant policy interceptor with metrics reporting.
     *
     * @param authorizer application policy decision service
     * @param deniedHandler application-specific denial exception factory
     * @param enforce whether rejected policies throw
     * @param metrics governance metrics port, nullable
     */
    public TenantPolicyAccessInterceptor(
            TenantAccessAuthorizer authorizer,
            TenantAccessDeniedHandler deniedHandler,
            boolean enforce,
            ChaosMetrics metrics) {
        this.authorizer = Objects.requireNonNull(authorizer, "authorizer must not be null");
        this.deniedHandler = Objects.requireNonNull(deniedHandler, "deniedHandler must not be null");
        this.enforce = enforce;
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
    }

    /**
     * Checks the method-level policy first and then the controller-level policy.
     *
     * @param request current HTTP request
     * @param response current HTTP response
     * @param handler resolved handler; non-controller handlers are allowed
     * @return {@code true} when processing may continue
     */
    @Override
    public boolean preHandle(
            HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod handlerMethod)
                || HttpMethod.OPTIONS.matches(request.getMethod())) {
            return true;
        }
        RequireTenantAccess access = resolveAnnotation(handlerMethod);
        if (access == null) {
            return true;
        }
        String policy = access.value() == null ? "" : access.value().trim();
        String feature = access.feature() == null ? "" : access.feature().trim();
        if (policy.isEmpty() && feature.isEmpty()) {
            throw new IllegalStateException("@RequireTenantAccess requires non-blank value or feature");
        }

        String tenantId = RequestContext.tenantId();
        if (!policy.isEmpty() && !authorizer.isAllowed(policy, tenantId)) {
            return reject(request, policy, "policy", tenantId);
        }
        if (!feature.isEmpty() && !isFeatureAllowed(feature, tenantId)) {
            return reject(request, "feature:" + feature, "feature", tenantId);
        }
        return true;
    }

    private boolean isFeatureAllowed(String feature, String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            return false;
        }
        Long quota = TenantContext.current()
                .map(TenantDescriptor::plan)
                .map(plan -> plan.quotas().get(feature))
                .orElse(null);
        if (quota != null) {
            return quota > 0L;
        }
        return authorizer.isAllowed("feature:" + feature, tenantId);
    }

    private boolean reject(HttpServletRequest request, String policyKey, String reason, String tenantId) {
        metrics.increment(ChaosMeterNames.TENANT_DENIED,
                ChaosMeterNames.TAG_SOURCE, "policy",
                ChaosMeterNames.TAG_REASON, reason);
        LOG.log(System.Logger.Level.WARNING,
                "Tenant access policy rejected: method={0}, path={1}, policy={2}, tenantId={3}, userId={4}",
                request.getMethod(), request.getRequestURI(), policyKey, tenantId, RequestContext.userId());
        if (enforce) {
            throw Objects.requireNonNull(
                    deniedHandler.accessDenied(policyKey, tenantId),
                    "deniedHandler must return an exception");
        }
        return true;
    }

    private static RequireTenantAccess resolveAnnotation(HandlerMethod handlerMethod) {
        RequireTenantAccess methodAccess = AnnotatedElementUtils.findMergedAnnotation(
                handlerMethod.getMethod(), RequireTenantAccess.class);
        if (methodAccess != null) {
            return methodAccess;
        }
        return AnnotatedElementUtils.findMergedAnnotation(
                handlerMethod.getBeanType(), RequireTenantAccess.class);
    }
}
