package com.chaos.security.config;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.security.api.access.AccessPolicyProperties;
import com.chaos.security.api.access.PolicyCombiningAlgorithm;
import com.chaos.security.api.access.PolicyDefinition;
import com.chaos.security.api.signature.ApiSignatureProperties;
import com.chaos.security.service.ServiceDelegationFilter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.validation.annotation.Validated;

/**
 * 安全模块配置属性。
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.security")
public class ChaosSecurityProperties {

    /**
     * 是否启用安全自动装配。
     */
    private boolean enabled = true;

    /**
     * 允许匿名访问的路径列表。
     */
    private String[] permitAll = {"/actuator/health/**"};

    /**
     * JWT 配置。
     */
    @Valid
    @NotNull(message = "chaos.security.jwt must not be null")
    private Jwt jwt = new Jwt();

    /**
     * 资源服务器 token 校验模式配置。
     */
    @Valid
    @NotNull(message = "chaos.security.token must not be null")
    private Token token = new Token();

    /**
     * opaque token introspection 配置。
     */
    @Valid
    @NotNull(message = "chaos.security.opaque-token must not be null")
    private OpaqueToken opaqueToken = new OpaqueToken();

    /**
     * 通用授权配置。
     */
    @Valid
    @NotNull(message = "chaos.security.access must not be null")
    private Access access = new Access();

    /**
     * 服务间委托身份校验配置。
     */
    @Valid
    @NotNull(message = "chaos.security.service-delegation must not be null")
    private ServiceDelegation serviceDelegation = new ServiceDelegation();

    /**
     * 是否启用 HTTP Basic。
     */
    private boolean httpBasicEnabled = false;

    /**
     * 开放 API 签名校验：命中路径的请求以 AppKey + HMAC 签名代替 Bearer token 认证。
     */
    @NestedConfigurationProperty
    @Valid
    @NotNull(message = "chaos.security.api-signature must not be null")
    private ApiSignatureProperties apiSignature = new ApiSignatureProperties();

    public ApiSignatureProperties getApiSignature() {
        return apiSignature;
    }

    public void setApiSignature(ApiSignatureProperties apiSignature) {
        this.apiSignature = apiSignature == null ? new ApiSignatureProperties() : apiSignature;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /**
     * 返回允许匿名访问路径的防御性副本。
     */
    public String[] getPermitAll() {
        return permitAll.clone();
    }

    /**
     * 设置允许匿名访问路径。
     */
    public void setPermitAll(String[] permitAll) {
        this.permitAll = permitAll == null ? new String[0] : permitAll.clone();
    }

    public Jwt getJwt() {
        return jwt;
    }

    public void setJwt(Jwt jwt) {
        this.jwt = jwt == null ? new Jwt() : jwt;
    }

    public Token getToken() {
        return token;
    }

    public void setToken(Token token) {
        this.token = token == null ? new Token() : token;
    }

    public OpaqueToken getOpaqueToken() {
        return opaqueToken;
    }

    public void setOpaqueToken(OpaqueToken opaqueToken) {
        this.opaqueToken = opaqueToken == null ? new OpaqueToken() : opaqueToken;
    }

    public Access getAccess() {
        return access;
    }

    public void setAccess(Access access) {
        this.access = access == null ? new Access() : access;
    }

    public ServiceDelegation getServiceDelegation() {
        return serviceDelegation;
    }

    public void setServiceDelegation(ServiceDelegation serviceDelegation) {
        this.serviceDelegation = serviceDelegation == null ? new ServiceDelegation() : serviceDelegation;
    }

    public boolean isHttpBasicEnabled() {
        return httpBasicEnabled;
    }

    public void setHttpBasicEnabled(boolean httpBasicEnabled) {
        this.httpBasicEnabled = httpBasicEnabled;
    }

    /**
     * 服务间委托身份配置。
     */
    public static class ServiceDelegation {

        /**
         * 是否启用自动装配的 {@link ServiceDelegationFilter}。
         */
        private boolean enabled = false;

        /**
         * 需要执行服务委托身份校验的路径模式（Spring PathPattern），默认仅作用于 {@code /internal/**}；
         * 配置为空列表时作用于全部路径（所有请求都必须是服务委托请求）。
         */
        private List<String> paths = List.of("/internal/**");

        /**
         * 服务凭证令牌必须包含的 OAuth2 scope。
         */
        @NotBlank(message = "chaos.security.service-delegation.required-scope must not be blank")
        private String requiredScope = "internal.delegate";

        /**
         * 受信服务调用方传递目标租户的请求头名称。
         */
        @NotBlank(message = "chaos.security.service-delegation.tenant-header must not be blank")
        private String tenantHeader = ChaosHeaders.TENANT_ID;

        /**
         * 受信服务调用方传递操作人的请求头名称。
         */
        @NotBlank(message = "chaos.security.service-delegation.operator-header must not be blank")
        private String operatorHeader = ChaosHeaders.USER_ID;

        /**
         * 是否要求必须携带非空的操作人请求头；设为 {@code false} 允许纯租户级后台服务委托调用。
         */
        private boolean requireOperator = true;

        /**
         * 委托请求允许的最大请求体字节数，非正数表示不限制。
         */
        private long maxBodyBytes = 1024 * 1024L;

        /**
         * 允许发起服务委托的 OAuth2 {@code clientId} 到调用方规则映射。
         */
        @Valid
        @NotNull(message = "chaos.security.service-delegation.callers must not be null")
        private Map<String, CallerRule> callers = new LinkedHashMap<>();

        /**
         * 转换为 {@link ServiceDelegationFilter.Caller} 映射表。
         */
        public Map<String, ServiceDelegationFilter.Caller> toCallerMap() {
            Map<String, ServiceDelegationFilter.Caller> result = new LinkedHashMap<>();
            List<String> unrestricted = new ArrayList<>();
            callers.forEach((clientId, rule) -> {
                if (clientId != null && !clientId.isBlank() && rule != null
                        && rule.getPathPrefixes().stream().allMatch(prefix -> prefix == null || prefix.isBlank())) {
                    unrestricted.add(clientId.trim());
                }
            });
            if (!unrestricted.isEmpty()) {
                throw new ChaosDiagnosticException(new ChaosDiagnostic(
                        "服务委托调用方未配置 path-prefixes：" + unrestricted,
                        List.of("path-prefixes 为空的调用方不允许访问任何路径（旧版本表示不限制路径，可代任意租户和用户调用全部接口）"),
                        List.of(
                                "为每个调用方配置 chaos.security.service-delegation.callers.<clientId>.path-prefixes，"
                                        + "例如 [\"/internal/orders\"]",
                                "确实需要放行全部路径时显式配置 path-prefixes: [\"/\"]")));
            }
            callers.forEach((clientId, rule) -> {
                if (clientId != null && !clientId.isBlank() && rule != null) {
                    String effectiveName = rule.getName() == null || rule.getName().isBlank()
                            ? clientId.trim()
                            : rule.getName().trim();
                    result.put(clientId.trim(), new ServiceDelegationFilter.Caller(effectiveName, rule.getPathPrefixes()));
                }
            });
            return result;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public List<String> getPaths() {
            return List.copyOf(paths);
        }

        public void setPaths(List<String> paths) {
            this.paths = paths == null ? List.of() : List.copyOf(paths);
        }

        public String getRequiredScope() {
            return requiredScope;
        }

        public void setRequiredScope(String requiredScope) {
            this.requiredScope = requiredScope == null || requiredScope.isBlank()
                    ? "internal.delegate"
                    : requiredScope.trim();
        }

        public String getTenantHeader() {
            return tenantHeader;
        }

        public void setTenantHeader(String tenantHeader) {
            this.tenantHeader = tenantHeader == null || tenantHeader.isBlank()
                    ? ChaosHeaders.TENANT_ID
                    : tenantHeader.trim();
        }

        public String getOperatorHeader() {
            return operatorHeader;
        }

        public void setOperatorHeader(String operatorHeader) {
            this.operatorHeader = operatorHeader == null || operatorHeader.isBlank()
                    ? ChaosHeaders.USER_ID
                    : operatorHeader.trim();
        }

        public boolean isRequireOperator() {
            return requireOperator;
        }

        public void setRequireOperator(boolean requireOperator) {
            this.requireOperator = requireOperator;
        }

        public long getMaxBodyBytes() {
            return maxBodyBytes;
        }

        public void setMaxBodyBytes(long maxBodyBytes) {
            this.maxBodyBytes = maxBodyBytes;
        }

        public Map<String, CallerRule> getCallers() {
            return callers;
        }

        public void setCallers(Map<String, CallerRule> callers) {
            this.callers = callers == null ? new LinkedHashMap<>() : new LinkedHashMap<>(callers);
        }
    }

    /**
     * 单个服务委托调用方规则。
     */
    public static class CallerRule {

        /**
         * 记录到 {@code ServiceCaller.required()} 的逻辑服务名；留空时默认使用客户端 {@code clientId}。
         */
        private String name;

        /**
         * 允许该服务访问的路径前缀列表，按路径段匹配；必须配置，为空时启动失败。需要放行全部路径时显式配置 {@code /}。
         */
        private List<String> pathPrefixes = new ArrayList<>();

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public List<String> getPathPrefixes() {
            return List.copyOf(pathPrefixes);
        }

        public void setPathPrefixes(List<String> pathPrefixes) {
            this.pathPrefixes = pathPrefixes == null ? new ArrayList<>() : new ArrayList<>(pathPrefixes);
        }
    }

    /**
     * RBAC/ABAC 通用授权配置。
     */
    public static class Access {

        /**
         * 具备这些角色时 RBAC 默认放行。
         */
        private List<String> adminRoles = List.of("admin");

        /**
         * 是否允许主体权限编码使用通配符，例如 order:* 覆盖 order:read。
         */
        private boolean wildcardPermissionEnabled = true;

        /**
         * 角色继承关系，键继承值中的全部角色，例如 admin: [manager]。
         */
        private Map<String, List<String>> roleHierarchy = Map.of();

        /**
         * policies 之间的合并算法；配置策略与 RBAC 之间恒为拒绝优先，DENY 策略始终可以否决 RBAC 放行。
         */
        private PolicyCombiningAlgorithm combiningAlgorithm = PolicyCombiningAlgorithm.DENY_OVERRIDES;

        /**
         * ABAC 授权策略。
         */
        private List<AccessPolicyProperties> policies = List.of();

        /**
         * 策略来源：config 只用本配置文件里的 policies；redis 额外从 Redis 读取策略，改完无需重启。
         */
        private PolicySourceType policySource = PolicySourceType.CONFIG;

        /**
         * 远端策略的本地缓存时长，也是策略改动生效的最大延迟；拉取失败时继续使用上一份快照。
         */
        @NotNull(message = "chaos.security.access.policy-cache-ttl must not be null")
        private Duration policyCacheTtl = Duration.ofSeconds(30);

        /**
         * 远端策略在 Redis 中的 key，值是与 policies 结构一致的 JSON 数组。
         */
        private String policyRedisKey = "chaos:security:access:policies";

        /**
         * 远端策略的本地快照文件路径（如 /var/lib/app/access-policies.json），默认不配置。
         * 配置后每次从 Redis 成功加载且内容变化时原子写入该文件；实例重启后若 Redis key 缺失，
         * 从快照恢复最后一次成功加载的策略，避免 DENY 规则因 key 被淘汰或误删而在重启后失效。
         */
        private String policySnapshotPath;

        public List<String> getAdminRoles() {
            return List.copyOf(adminRoles);
        }

        public void setAdminRoles(List<String> adminRoles) {
            this.adminRoles = adminRoles == null ? List.of() : List.copyOf(adminRoles);
        }

        public boolean isWildcardPermissionEnabled() {
            return wildcardPermissionEnabled;
        }

        public void setWildcardPermissionEnabled(boolean wildcardPermissionEnabled) {
            this.wildcardPermissionEnabled = wildcardPermissionEnabled;
        }

        public Map<String, List<String>> getRoleHierarchy() {
            return Map.copyOf(roleHierarchy);
        }

        public void setRoleHierarchy(Map<String, List<String>> roleHierarchy) {
            this.roleHierarchy = roleHierarchy == null ? Map.of() : Map.copyOf(roleHierarchy);
        }

        public PolicyCombiningAlgorithm getCombiningAlgorithm() {
            return combiningAlgorithm;
        }

        public void setCombiningAlgorithm(PolicyCombiningAlgorithm combiningAlgorithm) {
            this.combiningAlgorithm = combiningAlgorithm == null
                    ? PolicyCombiningAlgorithm.DENY_OVERRIDES
                    : combiningAlgorithm;
        }

        public List<AccessPolicyProperties> getPolicies() {
            return List.copyOf(policies);
        }

        public void setPolicies(List<AccessPolicyProperties> policies) {
            this.policies = policies == null ? List.of() : List.copyOf(policies);
        }

        public PolicySourceType getPolicySource() {
            return policySource;
        }

        public void setPolicySource(PolicySourceType policySource) {
            this.policySource = policySource == null ? PolicySourceType.CONFIG : policySource;
        }

        public Duration getPolicyCacheTtl() {
            return policyCacheTtl;
        }

        public void setPolicyCacheTtl(Duration policyCacheTtl) {
            this.policyCacheTtl = policyCacheTtl;
        }

        public String getPolicySnapshotPath() {
            return policySnapshotPath;
        }

        public void setPolicySnapshotPath(String policySnapshotPath) {
            this.policySnapshotPath = policySnapshotPath;
        }

        public String getPolicyRedisKey() {
            return policyRedisKey;
        }

        public void setPolicyRedisKey(String policyRedisKey) {
            this.policyRedisKey = policyRedisKey;
        }

        /**
         * 转换为框架内部的策略定义列表。
         */
        public List<PolicyDefinition> toPolicyDefinitions() {
            return policies.stream()
                    .filter(policy -> policy != null)
                    .map(AccessPolicyProperties::toDefinition)
                    .toList();
        }
    }

    /**
     * JWT 资源服务器配置。
     */
    public static class Jwt {

        /**
         * 是否启用 JWT 撤销检查。
         */
        private boolean revocationCheckEnabled = true;

        /**
         * 撤销服务（如 Redis）异常时是否放行。
         *
         * <p>默认 {@code false}（fail-closed，返回 503）：已注销或被踢下线的 token 不会因为黑名单存储故障而重新生效。
         * 对可用性要求高于撤销实时性的系统可以显式改为 {@code true}，此时异常只记录告警日志。</p>
         */
        private boolean revocationFailOpen = false;

        public boolean isRevocationFailOpen() {
            return revocationFailOpen;
        }

        public void setRevocationFailOpen(boolean revocationFailOpen) {
            this.revocationFailOpen = revocationFailOpen;
        }

        public boolean isRevocationCheckEnabled() {
            return revocationCheckEnabled;
        }

        public void setRevocationCheckEnabled(boolean revocationCheckEnabled) {
            this.revocationCheckEnabled = revocationCheckEnabled;
        }
    }

    /**
     * token 校验模式配置。
     */
    public static class Token {

        /**
         * token 校验类型；JWT 校验自包含 token，OPAQUE 通过授权服务器 introspection 校验引用 token。
         */
        @NotNull(message = "chaos.security.token.type must not be null")
        private TokenType type = TokenType.JWT;

        public TokenType getType() {
            return type;
        }

        public void setType(TokenType type) {
            this.type = type == null ? TokenType.JWT : type;
        }
    }

    /**
     * opaque token introspection 配置。
     */
    public static class OpaqueToken {

        /**
         * introspection 端点地址。
         */
        private String introspectionUri;

        /**
         * 调用 introspection 端点使用的 OAuth2 client_id。
         */
        private String clientId;

        /**
         * 调用 introspection 端点使用的 OAuth2 client_secret。
         */
        private String clientSecret;

        /**
         * introspection 成功结果的本地缓存时长，默认 30 秒；设为 0 关闭缓存。
         *
         * <p>缓存能避免每个请求都同步调用授权服务器，代价是 token 撤销后最多在该时长内仍被接受。</p>
         */
        @NotNull(message = "chaos.security.opaque-token.cache-ttl must not be null")
        private Duration cacheTtl = Duration.ofSeconds(30);

        /**
         * introspection 本地缓存最大条目数，默认 10000。
         */
        @Min(value = 1, message = "chaos.security.opaque-token.cache-max-size must be positive")
        private int cacheMaxSize = 10_000;

        /**
         * 连接授权服务器 introspection 端点的超时时间，默认 1 秒。
         */
        @NotNull(message = "chaos.security.opaque-token.connect-timeout must not be null")
        private Duration connectTimeout = Duration.ofSeconds(1);

        /**
         * 读取 introspection 响应的超时时间，默认 3 秒；避免授权服务器变慢时长期占用业务线程。
         */
        @NotNull(message = "chaos.security.opaque-token.read-timeout must not be null")
        private Duration readTimeout = Duration.ofSeconds(3);

        public Duration getCacheTtl() {
            return cacheTtl;
        }

        public void setCacheTtl(Duration cacheTtl) {
            this.cacheTtl = cacheTtl;
        }

        public int getCacheMaxSize() {
            return cacheMaxSize;
        }

        public void setCacheMaxSize(int cacheMaxSize) {
            this.cacheMaxSize = cacheMaxSize;
        }

        public Duration getConnectTimeout() {
            return connectTimeout;
        }

        public void setConnectTimeout(Duration connectTimeout) {
            this.connectTimeout = connectTimeout;
        }

        public Duration getReadTimeout() {
            return readTimeout;
        }

        public void setReadTimeout(Duration readTimeout) {
            this.readTimeout = readTimeout;
        }

        public String getIntrospectionUri() {
            return introspectionUri;
        }

        public void setIntrospectionUri(String introspectionUri) {
            this.introspectionUri = introspectionUri;
        }

        public String getClientId() {
            return clientId;
        }

        public void setClientId(String clientId) {
            this.clientId = clientId;
        }

        public String getClientSecret() {
            return clientSecret;
        }

        public void setClientSecret(String clientSecret) {
            this.clientSecret = clientSecret;
        }
    }

    /**
     * 资源服务器 token 类型。
     */
    public enum TokenType {
        /**
         * JWT 自包含 token。
         */
        JWT,
        /**
         * OAuth2 opaque/reference token。
         */
        OPAQUE
    }

    /**
     * ABAC 策略来源。
     */
    public enum PolicySourceType {
        /**
         * 只使用配置文件里的策略。
         */
        CONFIG,
        /**
         * 在配置文件策略之外，额外从 Redis 读取策略。
         */
        REDIS
    }
}
