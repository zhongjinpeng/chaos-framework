package com.chaos.tenant.servlet;

import com.chaos.core.net.RequestPaths;
import com.chaos.core.context.RequestContext;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.core.result.ApiResultJson;
import com.chaos.tenant.TenantAccessDecision;
import com.chaos.tenant.TenantAccessValidator;
import com.chaos.tenant.TenantContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.util.UrlPathHelper;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Servlet 服务的租户状态校验过滤器。
 *
 * <p>原先只有网关会调用 {@link TenantAccessValidator}，直接暴露或绕过网关访问的 Servlet 服务完全不校验
 * 租户状态（冻结、过期等）。该过滤器在认证过滤器之后读取 {@link RequestContext} 中的租户 ID，
 * 校验通过后写入 {@link TenantContext}，并在请求结束时清理，避免线程复用导致串租户。</p>
 *
 * <p>租户 ID 只来自认证结果或可信代理透传，本过滤器不读取任何客户端请求头。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class TenantAccessServletFilter extends OncePerRequestFilter {

    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    private static final UrlPathHelper PATH_HELPER = new UrlPathHelper();

    private final TenantAccessValidator validator;

    private final List<String> excludePaths;

    private final ChaosMetrics metrics;

    /**
     * 创建租户状态校验过滤器，不上报指标。
     *
     * @param validator 租户访问校验器
     * @param excludePaths 不校验租户的路径（Ant 风格），例如健康检查和登录接口
     */
    public TenantAccessServletFilter(TenantAccessValidator validator, List<String> excludePaths) {
        this(validator, excludePaths, null);
    }

    /**
     * 创建租户状态校验过滤器。
     *
     * @param metrics 治理指标上报端口，可为 {@code null}
     */
    public TenantAccessServletFilter(
            TenantAccessValidator validator, List<String> excludePaths, ChaosMetrics metrics) {
        this.validator = Objects.requireNonNull(validator, "validator must not be null");
        this.excludePaths = excludePaths == null ? List.of() : List.copyOf(excludePaths);
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
    }

    /**
     * 排除路径按应用内路径匹配（去掉 context-path、解码、移除 {@code ;} 参数）。
     *
     * <p>包含 {@code .}/{@code ..} 段、空段或反斜杠的歧义路径一律不排除、照常校验租户：
     * 否则 {@code /actuator/health/..;/../api/orders} 这类写法可能命中排除规则，跳过租户校验。</p>
     */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (excludePaths.isEmpty()) {
            return false;
        }
        String path = PATH_HELPER.getPathWithinApplication(request);
        if (RequestPaths.isAmbiguous(request.getRequestURI(), path)) {
            return false;
        }
        return excludePaths.stream().anyMatch(pattern -> PATH_MATCHER.match(pattern, path));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        TenantAccessDecision decision = validator.validate(RequestContext.tenantId());
        if (!decision.allowed()) {
            // 拒绝原因是低基数枚举（租户状态名或 missing），可以安全地作为标签。
            metrics.increment(ChaosMeterNames.TENANT_DENIED,
                    ChaosMeterNames.TAG_SOURCE, "servlet",
                    ChaosMeterNames.TAG_REASON, denialReason(decision));
            if (decision.malformed()) {
                // 畸形租户 ID 是请求错误，不是租户被拒绝。
                writeError(response, HttpServletResponse.SC_BAD_REQUEST, CommonErrorCode.BAD_REQUEST,
                        "tenant id is malformed");
            } else if (decision.unavailable()) {
                // 租户状态来源故障：503 让调用方重试，而不是把全平台请求都记成 403。
                writeError(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, CommonErrorCode.SERVICE_UNAVAILABLE,
                        CommonErrorCode.SERVICE_UNAVAILABLE.message());
            } else {
                writeForbidden(response);
            }
            return;
        }
        try {
            if (!decision.tenant().tenantId().isBlank()) {
                TenantContext.set(decision.tenant());
            }
            filterChain.doFilter(request, response);
        } finally {
            TenantContext.clear();
        }
    }

    /**
     * 把拒绝原因归一化为低基数标签值。
     */
    private static String denialReason(TenantAccessDecision decision) {
        if (decision.malformed()) {
            return "malformed";
        }
        if (decision.unavailable()) {
            return "unavailable";
        }
        String tenantId = decision.tenant().tenantId();
        if (tenantId == null || tenantId.isBlank()) {
            return "missing";
        }
        return decision.tenant().status() == null
                ? "unknown"
                : decision.tenant().status().name().toLowerCase(Locale.ROOT);
    }

    /**
     * 返回统一 JSON 结构，拒绝原因不回显给调用方，避免暴露租户状态细节。
     */
    private static void writeForbidden(HttpServletResponse response) throws IOException {
        writeError(response, HttpServletResponse.SC_FORBIDDEN, CommonErrorCode.FORBIDDEN, "tenant access denied");
    }

    private static void writeError(HttpServletResponse response, int status, CommonErrorCode errorCode, String message)
            throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/json");
        String traceId = RequestContext.current().map(RequestContextSnapshot::traceId).orElse("");
        response.getWriter().write(ApiResultJson.failure(errorCode, message, traceId));
    }
}
