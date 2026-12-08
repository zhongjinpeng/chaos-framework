package com.chaos.security.service;

import com.chaos.core.context.ContextMdcKeys;
import com.chaos.core.context.RequestContext;
import com.chaos.core.context.RequestContextAttributes;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.security.api.auth.ChaosJwtClaims;
import com.chaos.security.api.auth.LoginUser;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.slf4j.MDC;
import org.springframework.http.server.PathContainer;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * 服务间委托身份过滤器。
 *
 * <p>同时兼容 Opaque introspection（{@link BearerTokenAuthentication}）与自包含 JWT
 * （{@link JwtAuthenticationToken}）两种服务令牌模式：严格要求令牌为纯服务凭据（不得携带终端用户 {@code userId}，
 * 且若携带 {@code grantType} / {@code grant_type} 则必须为 {@code client_credentials}），防止普通用户令牌借用同客户端标识伪造委托身份。</p>
 *
 * <p>校验通过后，将委托租户与操作人同步写入 {@link SecurityContextHolder}、{@link RequestContext}、
 * {@link RequestContextAttributes} 以及 SLF4J {@link MDC}，并在请求结束后完整恢复进入前的上下文。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ServiceDelegationFilter extends OncePerRequestFilter {

    private final String requiredScope;

    private final Map<String, Caller> callers;

    private final String tenantHeader;

    private final String operatorHeader;

    private final long maxBodyBytes;

    private final boolean requireOperator;

    private final List<PathPattern> pathPatterns;

    /**
     * 创建服务委托身份过滤器（默认强制携带操作人请求头，并拦截进入该过滤器的全部请求）。
     *
     * @param requiredScope 服务令牌必须包含的 scope
     * @param callers 允许的服务客户端标识到调用方规则的映射
     * @param tenantHeader 受信调用方传递资源归属租户的请求头
     * @param operatorHeader 受信调用方传递操作人身份的请求头
     * @param maxBodyBytes 允许的最大请求体字节数，非正数表示不限制
     */
    public ServiceDelegationFilter(
            String requiredScope,
            Map<String, Caller> callers,
            String tenantHeader,
            String operatorHeader,
            long maxBodyBytes) {
        this(requiredScope, callers, tenantHeader, operatorHeader, maxBodyBytes, true, List.of());
    }

    /**
     * 创建可指定是否强制要求操作人请求头的服务委托身份过滤器。
     *
     * @param requiredScope 服务令牌必须包含的 scope
     * @param callers 允许的服务客户端标识到调用方规则的映射
     * @param tenantHeader 受信调用方传递资源归属租户的请求头
     * @param operatorHeader 受信调用方传递操作人身份的请求头
     * @param maxBodyBytes 允许的最大请求体字节数，非正数表示不限制
     * @param requireOperator 是否强制要求携带非空操作人请求头
     */
    public ServiceDelegationFilter(
            String requiredScope,
            Map<String, Caller> callers,
            String tenantHeader,
            String operatorHeader,
            long maxBodyBytes,
            boolean requireOperator) {
        this(requiredScope, callers, tenantHeader, operatorHeader, maxBodyBytes, requireOperator, List.of());
    }

    /**
     * 创建完整配置的服务委托身份过滤器。
     *
     * @param requiredScope 服务令牌必须包含的 scope
     * @param callers 允许的服务客户端标识到调用方规则的映射
     * @param tenantHeader 受信调用方传递资源归属租户的请求头
     * @param operatorHeader 受信调用方传递操作人身份的请求头
     * @param maxBodyBytes 允许的最大请求体字节数，非正数表示不限制
     * @param requireOperator 是否强制要求携带非空操作人请求头
     * @param paths 过滤器生效的路径模式列表；为空时对全部路径生效
     */
    public ServiceDelegationFilter(
            String requiredScope,
            Map<String, Caller> callers,
            String tenantHeader,
            String operatorHeader,
            long maxBodyBytes,
            boolean requireOperator,
            List<String> paths) {
        this.requiredScope = Objects.requireNonNull(requiredScope, "requiredScope must not be null");
        this.callers = callers == null ? Map.of() : Map.copyOf(callers);
        this.tenantHeader = Objects.requireNonNull(tenantHeader, "tenantHeader must not be null");
        this.operatorHeader = Objects.requireNonNull(operatorHeader, "operatorHeader must not be null");
        this.maxBodyBytes = maxBodyBytes;
        this.requireOperator = requireOperator;
        this.pathPatterns = paths == null
                ? List.of()
                : paths.stream()
                        .filter(pattern -> pattern != null && !pattern.isBlank())
                        .map(PathPatternParser.defaultInstance::parse)
                        .toList();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (pathPatterns.isEmpty()) {
            return false;
        }
        String appPath = PATH_HELPER.getPathWithinApplication(request);
        PathContainer container = PathContainer.parsePath(appPath == null ? "" : appPath);
        return pathPatterns.stream().noneMatch(pattern -> pattern.matches(container));
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        VerifiedServiceToken serviceToken = resolveServiceToken(authentication);
        if (serviceToken == null || !serviceToken.scopes().contains(requiredScope)) {
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        Caller caller = callers.get(serviceToken.clientId());
        String tenant = request.getHeader(tenantHeader);
        String operator = request.getHeader(operatorHeader);
        boolean hasOperator = operator != null && !operator.isBlank();
        boolean validOperator = hasOperator ? identity(operator) : !requireOperator;
        if (caller == null
                || !serviceToken.pureServiceCredential()
                || !identity(tenant)
                || !validOperator
                || !caller.allows(PATH_HELPER.getPathWithinApplication(request))) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        if (maxBodyBytes > 0 && request.getContentLengthLong() > maxBodyBytes) {
            response.sendError(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
            return;
        }
        HttpServletRequest effectiveRequest = maxBodyBytes > 0
                ? new BoundedBodyRequestWrapper(request, maxBodyBytes)
                : request;
        String effectiveUserId = hasOperator ? operator : "";
        String effectiveUsername = hasOperator ? operator : caller.name();
        var delegated = new UsernamePasswordAuthenticationToken(
                new LoginUser(effectiveUserId, effectiveUsername, tenant, Set.of(), Set.of()),
                null,
                serviceToken.scopes().stream()
                        .map(granted -> new SimpleGrantedAuthority("SCOPE_" + granted))
                        .toList());
        delegated.setDetails(caller.name());

        RequestContextSnapshot previousRequestCtx = RequestContext.current().orElse(null);
        Map<String, String> previousMdc = MDC.getCopyOfContextMap();
        Object previousTenantAttr = request.getAttribute(RequestContextAttributes.TENANT_ID);
        Object previousUserAttr = request.getAttribute(RequestContextAttributes.USER_ID);

        SecurityContextHolder.getContext().setAuthentication(delegated);
        RequestContext.setTenantId(tenant);
        request.setAttribute(RequestContextAttributes.TENANT_ID, tenant);
        MDC.put(ContextMdcKeys.TENANT_ID, tenant);
        if (hasOperator) {
            RequestContext.setUserId(operator);
            request.setAttribute(RequestContextAttributes.USER_ID, operator);
            MDC.put(ContextMdcKeys.USER_ID, operator);
        }
        try {
            chain.doFilter(effectiveRequest, response);
        } catch (Throwable ex) {
            if (hasPayloadTooLargeCause(ex)) {
                if (!response.isCommitted()) {
                    response.sendError(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
                }
                return;
            }
            if (ex instanceof ServletException servletException) {
                throw servletException;
            }
            if (ex instanceof IOException ioException) {
                throw ioException;
            }
            if (ex instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            if (ex instanceof Error error) {
                throw error;
            }
            throw new ServletException(ex);
        } finally {
            SecurityContextHolder.getContext().setAuthentication(authentication);
            restoreAttribute(request, RequestContextAttributes.TENANT_ID, previousTenantAttr);
            restoreAttribute(request, RequestContextAttributes.USER_ID, previousUserAttr);
            MDC.clear();
            if (previousMdc != null && !previousMdc.isEmpty()) {
                MDC.setContextMap(previousMdc);
            }
            if (previousRequestCtx == null) {
                RequestContext.clear();
            } else {
                RequestContext.set(previousRequestCtx);
            }
        }
    }

    private static void restoreAttribute(HttpServletRequest request, String name, Object previousValue) {
        if (previousValue == null) {
            request.removeAttribute(name);
        } else {
            request.setAttribute(name, previousValue);
        }
    }

    private static VerifiedServiceToken resolveServiceToken(Authentication authentication) {
        if (authentication instanceof BearerTokenAuthentication bearer) {
            Map<String, Object> attrs = bearer.getTokenAttributes();
            String client = firstNonBlank(
                    stringAttr(attrs, ChaosJwtClaims.CLIENT_ID),
                    stringAttr(attrs, "client_id"));
            boolean pure = isPureServiceAttributes(attrs);
            return new VerifiedServiceToken(client, bearer.getToken().getScopes(), pure);
        }
        if (authentication instanceof JwtAuthenticationToken jwtAuth) {
            Jwt jwt = jwtAuth.getToken();
            Map<String, Object> claims = jwt.getClaims();
            String client = firstNonBlank(
                    stringAttr(claims, ChaosJwtClaims.CLIENT_ID),
                    stringAttr(claims, "client_id"),
                    stringAttr(claims, "azp"),
                    jwt.getSubject());
            Set<String> scopes = extractJwtScopes(claims);
            boolean pure = isPureServiceAttributes(claims);
            return new VerifiedServiceToken(client, scopes, pure);
        }
        return null;
    }

    private static boolean isPureServiceAttributes(Map<String, Object> attributes) {
        if (attributes == null) {
            return false;
        }
        String userId = stringAttr(attributes, ChaosJwtClaims.USER_ID);
        if (!userId.isBlank()) {
            return false;
        }
        String grantType = firstNonBlank(
                stringAttr(attributes, ChaosJwtClaims.GRANT_TYPE),
                stringAttr(attributes, "grant_type"));
        return grantType.isBlank() || "client_credentials".equals(grantType);
    }

    private static Set<String> extractJwtScopes(Map<String, Object> claims) {
        Set<String> result = new LinkedHashSet<>();
        for (String key : List.of("scope", "scp")) {
            Object raw = claims.get(key);
            if (raw instanceof String text) {
                for (String item : text.split("\\s+")) {
                    if (!item.isBlank()) {
                        result.add(item.trim());
                    }
                }
            } else if (raw instanceof Collection<?> items) {
                for (Object item : items) {
                    if (item != null && !String.valueOf(item).isBlank()) {
                        result.add(String.valueOf(item).trim());
                    }
                }
            }
        }
        return Set.copyOf(result);
    }

    private static String stringAttr(Map<String, Object> map, String key) {
        Object val = map == null ? null : map.get(key);
        return val == null ? "" : String.valueOf(val).trim();
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return "";
    }

    private record VerifiedServiceToken(String clientId, Set<String> scopes, boolean pureServiceCredential) {
    }

    private static boolean hasPayloadTooLargeCause(Throwable ex) {
        Throwable cursor = ex;
        while (cursor != null) {
            if (cursor instanceof PayloadTooLargeException) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    private static final class PayloadTooLargeException extends IOException {
        private static final long serialVersionUID = 1L;
    }

    private static final class BoundedBodyRequestWrapper extends HttpServletRequestWrapper {

        private final long maxBytes;

        private BoundedBodyRequestWrapper(HttpServletRequest request, long maxBytes) {
            super(request);
            this.maxBytes = maxBytes;
        }

        @Override
        public java.io.BufferedReader getReader() throws IOException {
            String encoding = getCharacterEncoding();
            java.nio.charset.Charset charset = java.nio.charset.StandardCharsets.UTF_8;
            if (encoding != null && !encoding.isBlank()) {
                try {
                    charset = java.nio.charset.Charset.forName(encoding);
                } catch (RuntimeException ignored) {
                    charset = java.nio.charset.StandardCharsets.UTF_8;
                }
            }
            return new java.io.BufferedReader(new java.io.InputStreamReader(getInputStream(), charset));
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            ServletInputStream delegate = super.getInputStream();
            return new ServletInputStream() {
                private long readCount;

                @Override
                public int read() throws IOException {
                    int b = delegate.read();
                    if (b != -1 && ++readCount > maxBytes) {
                        throw new PayloadTooLargeException();
                    }
                    return b;
                }

                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    int n = delegate.read(b, off, len);
                    if (n > 0) {
                        readCount += n;
                        if (readCount > maxBytes) {
                            throw new PayloadTooLargeException();
                        }
                    }
                    return n;
                }

                @Override
                public boolean isFinished() {
                    return delegate.isFinished();
                }

                @Override
                public boolean isReady() {
                    return delegate.isReady();
                }

                @Override
                public void setReadListener(ReadListener readListener) {
                    delegate.setReadListener(readListener);
                }
            };
        }
    }

    /**
     * 解析应用内路径：去掉 context-path、解码并移除 {@code ;} 参数，避免直接匹配原始 URI。
     */
    private static final UrlPathHelper PATH_HELPER = new UrlPathHelper();

    private static boolean identity(String value) {
        return value != null
                && !value.isBlank()
                && value.length() <= 64
                && value.equals(value.strip())
                && value.chars().noneMatch(Character::isISOControl);
    }

    /**
     * 允许的服务调用方及其可访问的路径前缀。
     *
     * @param name 记录到认证 details 的调用方名称
     * @param pathPrefixes 允许访问的路径前缀；为空表示不限制路径
     */
    public record Caller(String name, List<String> pathPrefixes) {

        /**
         * 校验并复制调用方规则。
         */
        public Caller {
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("调用方名称不能为空");
            }
            pathPrefixes = pathPrefixes == null ? List.of() : List.copyOf(pathPrefixes);
        }

        /**
         * 判断路径是否落在允许的前缀内。
         *
         * <p>按路径段匹配：前缀 {@code /internal/orders} 允许 {@code /internal/orders} 与 {@code /internal/orders/**}，
         * 不允许 {@code /internal/orders-admin}。包含 {@code ..}、{@code .} 段或空段的歧义路径一律拒绝，
         * 防止用 {@code /internal/orders/../admin} 绕过前缀。</p>
         *
         * @param path 应用内路径（已去掉 context-path 并解码）
         * @return 允许访问返回 {@code true}
         */
        boolean allows(String path) {
            if (pathPrefixes.isEmpty()) {
                return true;
            }
            if (path == null || isAmbiguous(path)) {
                return false;
            }
            return pathPrefixes.stream().anyMatch(prefix -> matchesSegment(path, prefix));
        }

        private static boolean matchesSegment(String path, String prefix) {
            if (prefix == null || prefix.isBlank()) {
                return false;
            }
            String base = prefix.endsWith("/") ? prefix.substring(0, prefix.length() - 1) : prefix;
            return path.equals(base) || path.startsWith(base + "/");
        }

        private static boolean isAmbiguous(String path) {
            for (String segment : path.split("/", -1)) {
                if (segment.equals(".") || segment.equals("..")) {
                    return true;
                }
            }
            return path.contains("//") || path.contains("\\") || path.indexOf(';') >= 0;
        }
    }
}
