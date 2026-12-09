package com.chaos.gateway.config;

import com.chaos.core.resilience.ResiliencePolicy;
import com.chaos.security.api.access.AccessPolicyProperties;
import com.chaos.security.api.access.PolicyCombiningAlgorithm;
import com.chaos.security.api.access.PolicyDefinition;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Gateway 治理配置属性。
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.gateway")
public class ChaosGatewayProperties {

    /**
     * 是否启用网关鉴权。
     */
    private boolean authEnabled = true;

    /**
     * 是否启用灰度标签透传。
     */
    private boolean grayEnabled = true;

    /**
     * 鉴权白名单路径。
     */
    private List<String> whitelist = new ArrayList<>(List.of("/actuator/health/**"));

    /**
     * IP 黑名单。
     */
    private List<String> blacklist = new ArrayList<>();

    /**
     * 可信反向代理地址（精确 IP 或 CIDR）。
     *
     * <p>只有请求的直连地址命中该列表时才会解析 {@code X-Forwarded-For}/{@code X-Real-IP}；
     * 默认为空，表示网关直接暴露在公网，任何转发头都不可信，避免客户端伪造 IP 绕过黑名单和限流。</p>
     */
    private List<String> trustedProxies = new ArrayList<>();

    /**
     * 入站请求中需要无条件剔除的内部身份与治理请求头。
     *
     * <p>这些请求头只能由网关在认证与灰度打标后写入，客户端自带的值在入口处一律剥离（原始值仅暂存于交换属性），
     * 防止伪造用户身份、租户身份或灰度流量标签。</p>
     */
    private List<String> internalHeaders = new ArrayList<>(List.of("X-User-Id", "X-Tenant-Id", "X-Gray-Tag"));

    /**
     * 是否拒绝包含路径穿越或歧义编码（{@code ..}、{@code %2e}、{@code %2f}、{@code ;}、反斜杠等）的请求。
     *
     * <p>白名单按解码后的路径匹配，而下游容器会再做一次规范化；两者不一致时可能绕过鉴权，因此默认直接返回 400。</p>
     */
    private boolean rejectAmbiguousPath = true;

    /**
     * 由 Gateway 代理 OAuth2 token 请求时使用的保密客户端注册。
     *
     * <p>注册名称由路由上的 {@code OAuth2ClientAuthentication} 过滤器引用。这里必须配置原始客户端密钥，
     * 不能配置授权服务器保存的 BCrypt 摘要。</p>
     */
    @Valid
    @NotNull(message = "chaos.gateway.oauth2-clients must not be null")
    private Map<String, OAuth2Client> oauth2Clients = new LinkedHashMap<>();

    /**
     * 网关跨域访问配置；默认关闭，开启后由 Chaos 在路由匹配与鉴权前统一处理跨域请求。
     */
    @Valid
    @NotNull(message = "chaos.gateway.cors must not be null")
    private Cors cors = new Cors();

    /**
     * JWT 校验配置。
     */
    @Valid
    @NotNull(message = "chaos.gateway.jwt must not be null")
    private Jwt jwt = new Jwt();

    /**
     * token 校验模式配置。
     */
    @Valid
    @NotNull(message = "chaos.gateway.token must not be null")
    private Token token = new Token();

    /**
     * opaque token introspection 配置。
     */
    @Valid
    @NotNull(message = "chaos.gateway.opaque-token must not be null")
    private OpaqueToken opaqueToken = new OpaqueToken();

    /**
     * 租户状态治理配置。
     */
    @Valid
    @NotNull(message = "chaos.gateway.tenant must not be null")
    private Tenant tenant = new Tenant();

    /**
     * 全局限流配置。
     */
    @Valid
    @NotNull(message = "chaos.gateway.rate-limit must not be null")
    private RateLimit rateLimit = new RateLimit();

    /**
     * 统一降级配置。
     */
    @Valid
    @NotNull(message = "chaos.gateway.fallback must not be null")
    private Fallback fallback = new Fallback();

    /**
     * 路由级熔断、并发舱壁与超时预算配置。
     */
    @Valid
    @NotNull(message = "chaos.gateway.resilience must not be null")
    private Resilience resilience = new Resilience();

    /**
     * 网关粗粒度鉴权（RBAC/ABAC）配置。
     */
    @Valid
    @NotNull(message = "chaos.gateway.access must not be null")
    private Access access = new Access();

    /**
     * 灰度流量打标与外部请求头信任策略配置。
     */
    @Valid
    @NotNull(message = "chaos.gateway.gray must not be null")
    private Gray gray = new Gray();

    /**
     * 是否输出请求耗时日志。
     */
    private boolean requestTimingEnabled = true;

    public boolean isAuthEnabled() {
        return authEnabled;
    }

    public void setAuthEnabled(boolean authEnabled) {
        this.authEnabled = authEnabled;
    }

    public boolean isGrayEnabled() {
        return grayEnabled;
    }

    public void setGrayEnabled(boolean grayEnabled) {
        this.grayEnabled = grayEnabled;
    }

    public List<String> getWhitelist() {
        return whitelist;
    }

    public void setWhitelist(List<String> whitelist) {
        this.whitelist = whitelist == null ? new ArrayList<>() : whitelist;
    }

    public List<String> getBlacklist() {
        return blacklist;
    }

    public void setBlacklist(List<String> blacklist) {
        this.blacklist = blacklist == null ? new ArrayList<>() : blacklist;
    }

    public List<String> getTrustedProxies() {
        return trustedProxies;
    }

    public void setTrustedProxies(List<String> trustedProxies) {
        this.trustedProxies = trustedProxies == null ? new ArrayList<>() : trustedProxies;
    }

    public List<String> getInternalHeaders() {
        return internalHeaders;
    }

    public void setInternalHeaders(List<String> internalHeaders) {
        this.internalHeaders = internalHeaders == null ? new ArrayList<>() : internalHeaders;
    }

    public boolean isRejectAmbiguousPath() {
        return rejectAmbiguousPath;
    }

    public void setRejectAmbiguousPath(boolean rejectAmbiguousPath) {
        this.rejectAmbiguousPath = rejectAmbiguousPath;
    }

    public Map<String, OAuth2Client> getOauth2Clients() {
        return Map.copyOf(oauth2Clients);
    }

    public void setOauth2Clients(Map<String, OAuth2Client> oauth2Clients) {
        this.oauth2Clients = oauth2Clients == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(oauth2Clients);
    }

    public Cors getCors() {
        return cors;
    }

    public void setCors(Cors cors) {
        this.cors = cors == null ? new Cors() : cors;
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

    public Tenant getTenant() {
        return tenant;
    }

    public void setTenant(Tenant tenant) {
        this.tenant = tenant == null ? new Tenant() : tenant;
    }

    public RateLimit getRateLimit() {
        return rateLimit;
    }

    public void setRateLimit(RateLimit rateLimit) {
        this.rateLimit = rateLimit == null ? new RateLimit() : rateLimit;
    }

    public Access getAccess() {
        return access;
    }

    public void setAccess(Access access) {
        this.access = access == null ? new Access() : access;
    }

    public Fallback getFallback() {
        return fallback;
    }

    public void setFallback(Fallback fallback) {
        this.fallback = fallback == null ? new Fallback() : fallback;
    }

    public Resilience getResilience() {
        return resilience;
    }

    public void setResilience(Resilience resilience) {
        this.resilience = resilience == null ? new Resilience() : resilience;
    }

    public Gray getGray() {
        return gray;
    }

    public void setGray(Gray gray) {
        this.gray = gray == null ? new Gray() : gray;
    }

    public boolean isRequestTimingEnabled() {
        return requestTimingEnabled;
    }

    public void setRequestTimingEnabled(boolean requestTimingEnabled) {
        this.requestTimingEnabled = requestTimingEnabled;
    }

    /**
     * Gateway JWT 校验配置。
     */
    /**
     * 网关粗粒度鉴权配置。
     *
     * <p>字段与 {@code chaos.security.access.*} 同名同义，两边各写一份是为了保留各自的配置文档
     * （配置参考由字段 Javadoc 生成），装配逻辑通过 {@code AuthorizationManagerBuilder} 共用。</p>
     */
    public static class Access {

        /**
         * 是否启用网关粗粒度鉴权；默认关闭，避免升级后原有路由突然 403。
         */
        private boolean enabled = false;

        /**
         * 路径与权限的映射规则，按顺序匹配，第一条命中的规则生效。
         */
        private List<AccessRuleProperties> rules = List.of();

        /**
         * 具备这些角色时直接放行。
         */
        private List<String> adminRoles = new ArrayList<>(List.of("admin"));

        /**
         * 是否允许 token 中的权限编码使用通配符，例如 order:* 覆盖 order:read。
         */
        private boolean wildcardPermissionEnabled = true;

        /**
         * 角色继承关系，键继承值中的全部角色，例如 admin: [manager]。
         */
        private Map<String, List<String>> roleHierarchy = Map.of();

        /**
         * policies 之间的合并算法；配置策略与 RBAC 之间恒为拒绝优先。
         */
        private PolicyCombiningAlgorithm combiningAlgorithm = PolicyCombiningAlgorithm.DENY_OVERRIDES;

        /**
         * ABAC 策略，属性引用可用 subject.*、resource.*、environment.*（含 clientIp、http.method、http.path、time、dayOfWeek、epochMillis）。
         */
        private List<AccessPolicyProperties> policies = List.of();

        /**
         * 策略来源：CONFIG 只用本配置文件里的 policies；REDIS 额外从 Redis 读取动态策略。
         */
        @NotNull(message = "chaos.gateway.access.policy-source must not be null")
        private PolicySourceType policySource = PolicySourceType.CONFIG;

        /**
         * 远端策略的本地缓存时长，默认 30 秒。
         */
        @NotNull(message = "chaos.gateway.access.policy-cache-ttl must not be null")
        private Duration policyCacheTtl = Duration.ofSeconds(30);

        /**
         * 远端策略在 Redis 中的 key，值为与 policies 结构一致的 JSON 数组。
         */
        @NotBlank(message = "chaos.gateway.access.policy-redis-key must not be blank")
        private String policyRedisKey = "chaos:security:access:policies";

        /**
         * 远端策略的本地快照文件路径（如 /var/lib/app/access-policies.json），默认不配置。
         * 配置后每次从 Redis 成功加载且内容变化时原子写入该文件；实例重启后若 Redis key 缺失，
         * 从快照恢复最后一次成功加载的策略，避免 DENY 规则因 key 被淘汰或误删而在重启后失效。
         */
        private String policySnapshotPath;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public List<AccessRuleProperties> getRules() {
            return List.copyOf(rules);
        }

        public void setRules(List<AccessRuleProperties> rules) {
            this.rules = rules == null ? List.of() : List.copyOf(rules);
        }

        public List<String> getAdminRoles() {
            return List.copyOf(adminRoles);
        }

        public void setAdminRoles(List<String> adminRoles) {
            this.adminRoles = adminRoles == null ? new ArrayList<>() : new ArrayList<>(adminRoles);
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
            this.policyCacheTtl = policyCacheTtl == null ? Duration.ofSeconds(30) : policyCacheTtl;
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
            this.policyRedisKey = (policyRedisKey == null || policyRedisKey.isBlank())
                    ? "chaos:security:access:policies"
                    : policyRedisKey;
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

    public static class Jwt {

        /**
         * 是否在网关校验 JWT。
         */
        private boolean validationEnabled = true;

        /**
         * 是否在网关检查 JWT 撤销黑名单（需接入 {@code JwtRevocationService}，如 {@code chaos-redis-starter}）。
         */
        private boolean revocationCheckEnabled = true;

        /**
         * JWT 撤销黑名单服务（如 Redis）发生超时或不可用异常时是否放行请求。
         *
         * <p>默认 {@code false}（fail-closed，受控返回 503 JSON 响应）：已退出登录或被强制下线的令牌不会因为黑名单存储抖动而重新放行；
         * 对网关可用性优先级高于撤销实时性的场景可显式设为 {@code true}，此时异常记录告警日志与治理指标后放行。</p>
         */
        private boolean revocationFailOpen = false;

        /**
         * JWK Set URI。
         */
        private String jwkSetUri;

        /**
         * 期望的签发方（iss）；配置后签发方不一致的 token 会被拒绝。
         */
        private String issuerUri;

        /**
         * 允许的受众（aud）列表；配置后 token 的 aud 必须至少命中其中一个。
         */
        private List<String> audiences = new ArrayList<>();

        /**
         * 允许的 JWS 签名算法，默认只接受 RS256，防止算法混淆。
         */
        private List<String> jwsAlgorithms = new ArrayList<>(List.of("RS256"));

        /**
         * exp/nbf 校验允许的时钟偏差。
         */
        @NotNull(message = "chaos.gateway.jwt.clock-skew must not be null")
        private Duration clockSkew = Duration.ofSeconds(60);

        public String getIssuerUri() {
            return issuerUri;
        }

        public void setIssuerUri(String issuerUri) {
            this.issuerUri = issuerUri;
        }

        public List<String> getAudiences() {
            return audiences;
        }

        public void setAudiences(List<String> audiences) {
            this.audiences = audiences == null ? new ArrayList<>() : audiences;
        }

        public List<String> getJwsAlgorithms() {
            return jwsAlgorithms;
        }

        public void setJwsAlgorithms(List<String> jwsAlgorithms) {
            this.jwsAlgorithms = jwsAlgorithms == null ? new ArrayList<>() : jwsAlgorithms;
        }

        public Duration getClockSkew() {
            return clockSkew;
        }

        public void setClockSkew(Duration clockSkew) {
            this.clockSkew = clockSkew;
        }

        public boolean isValidationEnabled() {
            return validationEnabled;
        }

        public void setValidationEnabled(boolean validationEnabled) {
            this.validationEnabled = validationEnabled;
        }

        public boolean isRevocationCheckEnabled() {
            return revocationCheckEnabled;
        }

        public void setRevocationCheckEnabled(boolean revocationCheckEnabled) {
            this.revocationCheckEnabled = revocationCheckEnabled;
        }

        public boolean isRevocationFailOpen() {
            return revocationFailOpen;
        }

        public void setRevocationFailOpen(boolean revocationFailOpen) {
            this.revocationFailOpen = revocationFailOpen;
        }

        public String getJwkSetUri() {
            return jwkSetUri;
        }

        public void setJwkSetUri(String jwkSetUri) {
            this.jwkSetUri = jwkSetUri;
        }
    }

    /**
     * Gateway 代管的单个 OAuth2 保密客户端。
     */
    public static class OAuth2Client {

        /**
         * 发送给授权服务器的客户端 ID。
         */
        @NotBlank(message = "chaos.gateway.oauth2-clients.*.client-id must not be blank")
        private String clientId;

        /**
         * 发送给授权服务器的原始客户端密钥，建议通过环境变量注入。
         */
        @NotBlank(message = "chaos.gateway.oauth2-clients.*.client-secret must not be blank")
        private String clientSecret;

        /**
         * 允许通过该路由代理的 OAuth2 {@code grant_type}。默认 password、refresh_token、authorization_code、sms_code，
         * 不含 client_credentials：网关会为请求注入保密客户端凭据，如果放行 client_credentials，任何匿名调用方都能直接
         * 以该客户端身份换取 token。请求的 grant_type 缺失、重复或不在列表内时返回 400。
         */
        @NotNull(message = "chaos.gateway.oauth2-clients.*.allowed-grant-types must not be null")
        private Set<String> allowedGrantTypes = new LinkedHashSet<>(
                List.of("password", "refresh_token", "authorization_code", "sms_code"));

        public Set<String> getAllowedGrantTypes() {
            return allowedGrantTypes;
        }

        public void setAllowedGrantTypes(Set<String> allowedGrantTypes) {
            this.allowedGrantTypes = allowedGrantTypes == null ? new LinkedHashSet<>() : allowedGrantTypes;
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
     * Gateway 全局 CORS 配置。
     */
    public static class Cors {

        /**
         * 是否启用 Chaos 提供的 Gateway CORS 自动配置；默认关闭，避免升级后意外开放跨域访问。
         */
        private boolean enabled = false;

        /**
         * CORS 规则适用的路径模式。
         */
        @NotBlank(message = "chaos.gateway.cors.path-pattern must not be blank")
        private String pathPattern = "/**";

        /**
         * 允许跨域访问网关的精确来源；开启 CORS 时至少配置一个来源，不应使用通配符。
         */
        private List<String> allowedOrigins = new ArrayList<>();

        /**
         * 允许的跨域请求方法。
         */
        private List<String> allowedMethods = new ArrayList<>(List.of("GET", "POST", "OPTIONS"));

        /**
         * 允许浏览器跨域发送的请求头。
         */
        private List<String> allowedHeaders = new ArrayList<>(List.of("Authorization", "Content-Type", "Accept"));

        /**
         * 允许浏览器脚本读取的响应头。
         */
        private List<String> exposedHeaders = new ArrayList<>();

        /**
         * 是否允许浏览器携带凭据；启用时 allowed-origins 必须使用精确来源。
         */
        private boolean allowCredentials = true;

        /**
         * 浏览器缓存预检结果的时长。
         */
        @NotNull(message = "chaos.gateway.cors.max-age must not be null")
        private Duration maxAge = Duration.ofMinutes(30);

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getPathPattern() {
            return pathPattern;
        }

        public void setPathPattern(String pathPattern) {
            this.pathPattern = pathPattern;
        }

        public List<String> getAllowedOrigins() {
            return List.copyOf(allowedOrigins);
        }

        public void setAllowedOrigins(List<String> allowedOrigins) {
            this.allowedOrigins = allowedOrigins == null ? new ArrayList<>() : new ArrayList<>(allowedOrigins);
        }

        public List<String> getAllowedMethods() {
            return List.copyOf(allowedMethods);
        }

        public void setAllowedMethods(List<String> allowedMethods) {
            this.allowedMethods = allowedMethods == null ? new ArrayList<>() : new ArrayList<>(allowedMethods);
        }

        public List<String> getAllowedHeaders() {
            return List.copyOf(allowedHeaders);
        }

        public void setAllowedHeaders(List<String> allowedHeaders) {
            this.allowedHeaders = allowedHeaders == null ? new ArrayList<>() : new ArrayList<>(allowedHeaders);
        }

        public List<String> getExposedHeaders() {
            return List.copyOf(exposedHeaders);
        }

        public void setExposedHeaders(List<String> exposedHeaders) {
            this.exposedHeaders = exposedHeaders == null ? new ArrayList<>() : new ArrayList<>(exposedHeaders);
        }

        public boolean isAllowCredentials() {
            return allowCredentials;
        }

        public void setAllowCredentials(boolean allowCredentials) {
            this.allowCredentials = allowCredentials;
        }

        public Duration getMaxAge() {
            return maxAge;
        }

        public void setMaxAge(Duration maxAge) {
            this.maxAge = maxAge;
        }
    }

    /**
     * Gateway token 校验模式配置。
     */
    public static class Token {

        /**
         * token 校验类型；JWT 校验自包含 token，OPAQUE 通过授权服务器 introspection 校验引用 token。
         */
        @NotNull(message = "chaos.gateway.token.type must not be null")
        private TokenType type = TokenType.JWT;

        public TokenType getType() {
            return type;
        }

        public void setType(TokenType type) {
            this.type = type;
        }
    }

    /**
     * Gateway opaque token introspection 配置。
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
         * introspection 成功结果的本地缓存时长；实际 TTL 取该值与 token exp 的较小值，0 表示不缓存。
         *
         * <p>缓存会让已撤销 token 在 TTL 内继续可用，属于性能与撤销实时性的折中。</p>
         */
        @NotNull(message = "chaos.gateway.opaque-token.cache-ttl must not be null")
        private Duration cacheTtl = Duration.ofSeconds(30);

        /**
         * introspection 本地缓存最多保留的 token 数。
         */
        @Min(value = 1, message = "chaos.gateway.opaque-token.cache-max-size must be positive")
        private int cacheMaxSize = 10_000;

        /**
         * 调用 introspection 端点的整体超时时间，避免授权服务器变慢拖垮网关。
         */
        @NotNull(message = "chaos.gateway.opaque-token.timeout must not be null")
        private Duration timeout = Duration.ofSeconds(3);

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

        public Duration getTimeout() {
            return timeout;
        }

        public void setTimeout(Duration timeout) {
            this.timeout = timeout;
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
     * Gateway 租户治理配置。
     */
    public static class Tenant {

        /**
         * 是否启用租户状态校验。
         */
        private boolean enabled = true;

        /**
         * 租户 ID 缺失、未知或不可访问时是否拒绝请求。
         */
        private boolean failClosed = true;

        /**
         * 租户 ID 请求头名称。
         */
        @NotBlank(message = "chaos.gateway.tenant.header-name must not be blank")
        private String headerName = "X-Tenant-Id";

        /**
         * 已认证但 token 中没有租户 claim 的请求（平台用户、client_credentials 等）是否允许通过租户请求头选择租户。
         * 默认 {@code false}：这类请求携带租户请求头时返回 403，防止任意选择租户并透传给下游。
         * 开启前请确认下游服务会校验调用方对目标租户的访问权限（例如平台管理员权限）。
         */
        private boolean allowAuthenticatedTenantSelection = false;

        public boolean isAllowAuthenticatedTenantSelection() {
            return allowAuthenticatedTenantSelection;
        }

        public void setAllowAuthenticatedTenantSelection(boolean allowAuthenticatedTenantSelection) {
            this.allowAuthenticatedTenantSelection = allowAuthenticatedTenantSelection;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isFailClosed() {
            return failClosed;
        }

        public void setFailClosed(boolean failClosed) {
            this.failClosed = failClosed;
        }

        public String getHeaderName() {
            return headerName;
        }

        public void setHeaderName(String headerName) {
            this.headerName = headerName;
        }
    }

    /**
     * Gateway 全局限流配置。
     */
    public static class RateLimit {

        /**
         * 是否启用网关全局限流。
         */
        private boolean enabled = false;

        /**
         * 限流器异常时是否放行。
         */
        private boolean failOpen = true;

        /**
         * 默认每秒许可数。
         */
        @Min(value = 1, message = "chaos.gateway.rate-limit.default-permits-per-second must be positive")
        private int defaultPermitsPerSecond = 100;

        /**
         * 默认内存限流器最多保留的 key 数。
         */
        @Min(value = 1, message = "chaos.gateway.rate-limit.max-local-keys must be positive")
        private int maxLocalKeys = 10_000;

        /**
         * 跳过限流的路径（Ant 风格）。
         *
         * <p>与鉴权白名单相互独立：登录、验证码等接口通常在鉴权白名单中，但恰恰最需要限流。</p>
         */
        @NotNull(message = "chaos.gateway.rate-limit.skip-paths must not be null")
        private List<String> skipPaths = new ArrayList<>(List.of("/actuator/health/**"));

        public List<String> getSkipPaths() {
            return skipPaths;
        }

        public void setSkipPaths(List<String> skipPaths) {
            this.skipPaths = skipPaths == null ? new ArrayList<>() : skipPaths;
        }

        /**
         * 默认限流 key 维度。
         */
        @NotNull(message = "chaos.gateway.rate-limit.key-types must not be null")
        private List<KeyType> keyTypes = new ArrayList<>(List.of(KeyType.ROUTE, KeyType.TENANT, KeyType.USER, KeyType.IP));

        /**
         * 路径级限流规则。
         */
        @Valid
        @NotNull(message = "chaos.gateway.rate-limit.rules must not be null")
        private List<Rule> rules = new ArrayList<>();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isFailOpen() {
            return failOpen;
        }

        public void setFailOpen(boolean failOpen) {
            this.failOpen = failOpen;
        }

        public int getDefaultPermitsPerSecond() {
            return defaultPermitsPerSecond;
        }

        public void setDefaultPermitsPerSecond(int defaultPermitsPerSecond) {
            this.defaultPermitsPerSecond = defaultPermitsPerSecond;
        }

        public int getMaxLocalKeys() {
            return maxLocalKeys;
        }

        public void setMaxLocalKeys(int maxLocalKeys) {
            this.maxLocalKeys = maxLocalKeys;
        }

        public List<KeyType> getKeyTypes() {
            return keyTypes;
        }

        public void setKeyTypes(List<KeyType> keyTypes) {
            this.keyTypes = keyTypes == null ? new ArrayList<>() : keyTypes;
        }

        public List<Rule> getRules() {
            return rules;
        }

        public void setRules(List<Rule> rules) {
            this.rules = rules == null ? new ArrayList<>() : rules;
        }
    }

    /**
     * 限流 key 维度。
     */
    public enum KeyType {
        /**
         * Gateway routeId。
         */
        ROUTE,
        /**
         * 请求路径。
         */
        PATH,
        /**
         * 客户端 IP。
         */
        IP,
        /**
         * 用户 ID。
         */
        USER,
        /**
         * 租户 ID。
         */
        TENANT
    }

    /**
     * 路径级限流规则。
     */
    public static class Rule {

        /**
         * 规则 ID。
         */
        @NotBlank(message = "chaos.gateway.rate-limit.rules.id must not be blank")
        private String id;

        /**
         * Ant 风格路径表达式。
         */
        @NotBlank(message = "chaos.gateway.rate-limit.rules.path-pattern must not be blank")
        private String pathPattern;

        /**
         * 每秒许可数。
         */
        @Min(value = 1, message = "chaos.gateway.rate-limit.rules.permits-per-second must be positive")
        private int permitsPerSecond = 100;

        /**
         * 当前规则使用的 key 维度；为空时使用默认维度。
         */
        @NotNull(message = "chaos.gateway.rate-limit.rules.key-types must not be null")
        private List<KeyType> keyTypes = new ArrayList<>();

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public String getPathPattern() {
            return pathPattern;
        }

        public void setPathPattern(String pathPattern) {
            this.pathPattern = pathPattern;
        }

        public int getPermitsPerSecond() {
            return permitsPerSecond;
        }

        public void setPermitsPerSecond(int permitsPerSecond) {
            this.permitsPerSecond = permitsPerSecond;
        }

        public List<KeyType> getKeyTypes() {
            return keyTypes;
        }

        public void setKeyTypes(List<KeyType> keyTypes) {
            this.keyTypes = keyTypes == null ? new ArrayList<>() : keyTypes;
        }
    }

    /**
     * Gateway 统一降级配置。
     */
    public static class Fallback {

        /**
         * 是否启用 Gateway 统一降级异常处理。
         */
        private boolean enabled = true;

        /**
         * 是否把未知异常也转换为统一 JSON。
         */
        private boolean includeUnhandled = true;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isIncludeUnhandled() {
            return includeUnhandled;
        }

        public void setIncludeUnhandled(boolean includeUnhandled) {
            this.includeUnhandled = includeUnhandled;
        }
    }

    /**
     * Gateway 路由级熔断、并发舱壁与超时预算配置。
     */
    public static class Resilience {

        /**
         * 是否启用 Gateway 路由级断路器、并发舱壁与超时保护，默认开启。
         */
        private boolean enabled = true;

        /**
         * 触发断路器打开的失败率百分比阈值（1..100）。
         */
        @Min(value = 1, message = "chaos.gateway.resilience.failure-rate-threshold-pct must be >= 1")
        @Max(value = 100, message = "chaos.gateway.resilience.failure-rate-threshold-pct must be <= 100")
        private int failureRateThresholdPct = 50;

        /**
         * 滑动统计窗口大小（按最近请求数统计）。
         */
        @Min(value = 1, message = "chaos.gateway.resilience.sliding-window-size must be >= 1")
        private int slidingWindowSize = 20;

        /**
         * 触发失败率计算前至少需要的调用次数。
         */
        @Min(value = 1, message = "chaos.gateway.resilience.minimum-number-of-calls must be >= 1")
        private int minimumNumberOfCalls = 10;

        /**
         * 断路器处于 OPEN 状态后的冷却等待时间。
         */
        @NotNull(message = "chaos.gateway.resilience.wait-duration-in-open-state must not be null")
        private Duration waitDurationInOpenState = Duration.ofSeconds(15);

        /**
         * 半开探测期允许放行的请求数。
         */
        @Min(value = 1, message = "chaos.gateway.resilience.permitted-number-of-calls-in-half-open-state must be >= 1")
        private int permittedNumberOfCallsInHalfOpenState = 5;

        /**
         * 单路由最大并发在途请求数；0 表示不限制并发。
         */
        @Min(value = 0, message = "chaos.gateway.resilience.max-concurrent-calls must be >= 0")
        private int maxConcurrentCalls = 0;

        /**
         * 路由转发超时预算；留空表示沿用网关全局或路由 HTTPClient 超时设置。
         */
        private Duration callTimeout;

        /**
         * 按路由 ID（如 {@code example-order-service}）覆盖默认熔断、舱壁与超时预算策略。
         */
        @Valid
        @NotNull(message = "chaos.gateway.resilience.rules must not be null")
        private Map<String, RouteResilienceRule> rules = new LinkedHashMap<>();

        /**
         * 转换为内核默认弹性策略。
         */
        public ResiliencePolicy toDefaultPolicy() {
            return new ResiliencePolicy(
                    failureRateThresholdPct,
                    slidingWindowSize,
                    minimumNumberOfCalls,
                    waitDurationInOpenState,
                    permittedNumberOfCallsInHalfOpenState,
                    maxConcurrentCalls,
                    callTimeout);
        }

        /**
         * 将按路由 ID 配置的覆盖规则转为策略映射。
         */
        public Map<String, ResiliencePolicy> toPolicyOverrides() {
            Map<String, ResiliencePolicy> result = new LinkedHashMap<>();
            rules.forEach((routeId, rule) -> {
                if (routeId != null && !routeId.isBlank() && rule != null) {
                    result.put(routeId, rule.toPolicy(this));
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

        public int getFailureRateThresholdPct() {
            return failureRateThresholdPct;
        }

        public void setFailureRateThresholdPct(int failureRateThresholdPct) {
            this.failureRateThresholdPct = failureRateThresholdPct;
        }

        public int getSlidingWindowSize() {
            return slidingWindowSize;
        }

        public void setSlidingWindowSize(int slidingWindowSize) {
            this.slidingWindowSize = slidingWindowSize;
        }

        public int getMinimumNumberOfCalls() {
            return minimumNumberOfCalls;
        }

        public void setMinimumNumberOfCalls(int minimumNumberOfCalls) {
            this.minimumNumberOfCalls = minimumNumberOfCalls;
        }

        public Duration getWaitDurationInOpenState() {
            return waitDurationInOpenState;
        }

        public void setWaitDurationInOpenState(Duration waitDurationInOpenState) {
            this.waitDurationInOpenState = waitDurationInOpenState == null
                    ? Duration.ofSeconds(15)
                    : waitDurationInOpenState;
        }

        public int getPermittedNumberOfCallsInHalfOpenState() {
            return permittedNumberOfCallsInHalfOpenState;
        }

        public void setPermittedNumberOfCallsInHalfOpenState(int permittedNumberOfCallsInHalfOpenState) {
            this.permittedNumberOfCallsInHalfOpenState = permittedNumberOfCallsInHalfOpenState;
        }

        public int getMaxConcurrentCalls() {
            return maxConcurrentCalls;
        }

        public void setMaxConcurrentCalls(int maxConcurrentCalls) {
            this.maxConcurrentCalls = maxConcurrentCalls;
        }

        public Duration getCallTimeout() {
            return callTimeout;
        }

        public void setCallTimeout(Duration callTimeout) {
            this.callTimeout = callTimeout;
        }

        public Map<String, RouteResilienceRule> getRules() {
            return rules;
        }

        public void setRules(Map<String, RouteResilienceRule> rules) {
            this.rules = rules == null ? new LinkedHashMap<>() : rules;
        }
    }

    /**
     * 按路由覆盖熔断、并发舱壁与超时预算配置。未显式指定的字段继承全局 {@code chaos.gateway.resilience} 默认值。
     */
    public static class RouteResilienceRule {

        @Min(value = 1, message = "chaos.gateway.resilience.rules.failure-rate-threshold-pct must be >= 1")
        @Max(value = 100, message = "chaos.gateway.resilience.rules.failure-rate-threshold-pct must be <= 100")
        private Integer failureRateThresholdPct;

        @Min(value = 1, message = "chaos.gateway.resilience.rules.sliding-window-size must be >= 1")
        private Integer slidingWindowSize;

        @Min(value = 1, message = "chaos.gateway.resilience.rules.minimum-number-of-calls must be >= 1")
        private Integer minimumNumberOfCalls;

        private Duration waitDurationInOpenState;

        @Min(value = 1, message = "chaos.gateway.resilience.rules.permitted-number-of-calls-in-half-open-state must be >= 1")
        private Integer permittedNumberOfCallsInHalfOpenState;

        @Min(value = 0, message = "chaos.gateway.resilience.rules.max-concurrent-calls must be >= 0")
        private Integer maxConcurrentCalls;

        private Duration callTimeout;

        ResiliencePolicy toPolicy(Resilience defaults) {
            return new ResiliencePolicy(
                    failureRateThresholdPct != null ? failureRateThresholdPct : defaults.getFailureRateThresholdPct(),
                    slidingWindowSize != null ? slidingWindowSize : defaults.getSlidingWindowSize(),
                    minimumNumberOfCalls != null ? minimumNumberOfCalls : defaults.getMinimumNumberOfCalls(),
                    waitDurationInOpenState != null ? waitDurationInOpenState : defaults.getWaitDurationInOpenState(),
                    permittedNumberOfCallsInHalfOpenState != null
                            ? permittedNumberOfCallsInHalfOpenState
                            : defaults.getPermittedNumberOfCallsInHalfOpenState(),
                    maxConcurrentCalls != null ? maxConcurrentCalls : defaults.getMaxConcurrentCalls(),
                    callTimeout != null ? callTimeout : defaults.getCallTimeout());
        }

        public Integer getFailureRateThresholdPct() {
            return failureRateThresholdPct;
        }

        public void setFailureRateThresholdPct(Integer failureRateThresholdPct) {
            this.failureRateThresholdPct = failureRateThresholdPct;
        }

        public Integer getSlidingWindowSize() {
            return slidingWindowSize;
        }

        public void setSlidingWindowSize(Integer slidingWindowSize) {
            this.slidingWindowSize = slidingWindowSize;
        }

        public Integer getMinimumNumberOfCalls() {
            return minimumNumberOfCalls;
        }

        public void setMinimumNumberOfCalls(Integer minimumNumberOfCalls) {
            this.minimumNumberOfCalls = minimumNumberOfCalls;
        }

        public Duration getWaitDurationInOpenState() {
            return waitDurationInOpenState;
        }

        public void setWaitDurationInOpenState(Duration waitDurationInOpenState) {
            this.waitDurationInOpenState = waitDurationInOpenState;
        }

        public Integer getPermittedNumberOfCallsInHalfOpenState() {
            return permittedNumberOfCallsInHalfOpenState;
        }

        public void setPermittedNumberOfCallsInHalfOpenState(Integer permittedNumberOfCallsInHalfOpenState) {
            this.permittedNumberOfCallsInHalfOpenState = permittedNumberOfCallsInHalfOpenState;
        }

        public Integer getMaxConcurrentCalls() {
            return maxConcurrentCalls;
        }

        public void setMaxConcurrentCalls(Integer maxConcurrentCalls) {
            this.maxConcurrentCalls = maxConcurrentCalls;
        }

        public Duration getCallTimeout() {
            return callTimeout;
        }

        public void setCallTimeout(Duration callTimeout) {
            this.callTimeout = callTimeout;
        }
    }

    /**
     * Gateway 灰度流量打标与防伪配置。
     */
    public static class Gray {

        /**
         * 是否允许信任外部客户端直接传入的 {@code X-Gray-Tag} 请求头；默认 {@code false}，防止外部伪造灰度头刺探金丝雀节点。
         */
        private boolean allowExternalGrayTag = false;

        /**
         * 灰度流量染色规则列表，按配置顺序匹配，首条命中规则生效。
         */
        @Valid
        @NotNull(message = "chaos.gateway.gray.rules must not be null")
        private List<GrayRule> rules = new ArrayList<>();

        public boolean isAllowExternalGrayTag() {
            return allowExternalGrayTag;
        }

        public void setAllowExternalGrayTag(boolean allowExternalGrayTag) {
            this.allowExternalGrayTag = allowExternalGrayTag;
        }

        public List<GrayRule> getRules() {
            return rules;
        }

        public void setRules(List<GrayRule> rules) {
            this.rules = rules == null ? new ArrayList<>() : rules;
        }
    }

    /**
     * Gateway 灰度染色匹配规则。同一条规则内配置的多个非空维度为逻辑与（AND）关系。
     */
    public static class GrayRule {

        /**
         * 规则标识（可选，用于排查与配置说明）。
         */
        private String id;

        /**
         * 命中规则后打入下游请求头 {@code X-Gray-Tag} 的目标灰度标签值。
         */
        @NotBlank(message = "chaos.gateway.gray.rules.tag must not be blank")
        private String tag;

        /**
         * 可选的 Ant 风格路径匹配表达式；为空时匹配所有路径。
         */
        private String pathPattern;

        /**
         * 匹配的已认证/已解析租户 ID 集合；为空时不限制租户。
         */
        @NotNull(message = "chaos.gateway.gray.rules.tenants must not be null")
        private List<String> tenants = new ArrayList<>();

        /**
         * 匹配的已认证用户 ID 集合；为空时不限制用户。
         */
        @NotNull(message = "chaos.gateway.gray.rules.users must not be null")
        private List<String> users = new ArrayList<>();

        /**
         * 匹配的入站请求头键值对（期望值为 {@code *} 时仅校验非空白存在）；为空时不限制请求头。
         */
        @NotNull(message = "chaos.gateway.gray.rules.headers must not be null")
        private Map<String, String> headers = new LinkedHashMap<>();

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public String getTag() {
            return tag;
        }

        public void setTag(String tag) {
            this.tag = tag;
        }

        public String getPathPattern() {
            return pathPattern;
        }

        public void setPathPattern(String pathPattern) {
            this.pathPattern = pathPattern;
        }

        public List<String> getTenants() {
            return tenants;
        }

        public void setTenants(List<String> tenants) {
            this.tenants = tenants == null ? new ArrayList<>() : tenants;
        }

        public List<String> getUsers() {
            return users;
        }

        public void setUsers(List<String> users) {
            this.users = users == null ? new ArrayList<>() : users;
        }

        public Map<String, String> getHeaders() {
            return headers;
        }

        public void setHeaders(Map<String, String> headers) {
            this.headers = headers == null ? new LinkedHashMap<>() : new LinkedHashMap<>(headers);
        }
    }

    /**
     * Gateway ABAC 策略来源。
     */
    public enum PolicySourceType {
        /**
         * 只使用配置文件里的策略。
         */
        CONFIG,
        /**
         * 在配置文件策略之外，额外从 Redis 读取动态策略。
         */
        REDIS
    }

    /**
     * Gateway token 类型。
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
}
