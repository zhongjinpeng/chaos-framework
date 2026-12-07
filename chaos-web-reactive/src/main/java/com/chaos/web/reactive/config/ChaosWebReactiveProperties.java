package com.chaos.web.reactive.config;

import com.chaos.core.resilience.ResiliencePolicy;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * WebFlux 响应式业务服务配置属性（{@code chaos.web.reactive.*}）。
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.web.reactive")
public class ChaosWebReactiveProperties {

    /**
     * 是否启用响应式业务 Web 治理装配（包含统一响应、全局异常、Trace、限流、幂等与基础安全响应头）。
     */
    private boolean enabled = true;

    /**
     * 是否自动将控制器非 {@code ApiResult} 返回值包装为统一 {@code ApiResult}。
     */
    private boolean responseWrapEnabled = true;

    /**
     * 跳过统一响应自动包装的请求路径模式（Ant 风格）。
     */
    @NotNull(message = "chaos.web.reactive.response-wrap-exclude-paths must not be null")
    private List<String> responseWrapExcludePaths = new ArrayList<>(
            List.of("/actuator/**", "/v3/api-docs/**", "/swagger-ui/**"));

    /**
     * 是否启用响应式 Trace / 身份上下文透传过滤器。
     */
    private boolean traceEnabled = true;

    /**
     * 是否输出响应式结构化请求耗时日志（{@code event=request_timing}）。
     */
    private boolean requestTimingEnabled = true;

    /**
     * 是否启用基础安全响应头与查询参数危险片段拦截。
     */
    private boolean xssEnabled = true;

    /**
     * 响应式限流配置。
     */
    @Valid
    @NotNull(message = "chaos.web.reactive.rate-limit must not be null")
    private RateLimit rateLimit = new RateLimit();

    /**
     * 响应式幂等防重配置。
     */
    @Valid
    @NotNull(message = "chaos.web.reactive.idempotent must not be null")
    private Idempotent idempotent = new Idempotent();

    /**
     * 反向代理与身份请求头信任配置。
     */
    @Valid
    @NotNull(message = "chaos.web.reactive.forwarding must not be null")
    private Forwarding forwarding = new Forwarding();

    /**
     * 响应式资源服务器 Bearer 认证配置。
     */
    @Valid
    @NotNull(message = "chaos.web.reactive.security must not be null")
    private Security security = new Security();

    /**
     * 响应式出站 {@code WebClient} 治理配置。
     */
    @Valid
    @NotNull(message = "chaos.web.reactive.client must not be null")
    private Client client = new Client();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isResponseWrapEnabled() {
        return responseWrapEnabled;
    }

    public void setResponseWrapEnabled(boolean responseWrapEnabled) {
        this.responseWrapEnabled = responseWrapEnabled;
    }

    public List<String> getResponseWrapExcludePaths() {
        return responseWrapExcludePaths;
    }

    public void setResponseWrapExcludePaths(List<String> responseWrapExcludePaths) {
        this.responseWrapExcludePaths = responseWrapExcludePaths == null
                ? new ArrayList<>()
                : responseWrapExcludePaths;
    }

    public boolean isTraceEnabled() {
        return traceEnabled;
    }

    public void setTraceEnabled(boolean traceEnabled) {
        this.traceEnabled = traceEnabled;
    }

    public boolean isRequestTimingEnabled() {
        return requestTimingEnabled;
    }

    public void setRequestTimingEnabled(boolean requestTimingEnabled) {
        this.requestTimingEnabled = requestTimingEnabled;
    }

    public boolean isXssEnabled() {
        return xssEnabled;
    }

    public void setXssEnabled(boolean xssEnabled) {
        this.xssEnabled = xssEnabled;
    }

    public RateLimit getRateLimit() {
        return rateLimit;
    }

    public void setRateLimit(RateLimit rateLimit) {
        this.rateLimit = rateLimit == null ? new RateLimit() : rateLimit;
    }

    public Idempotent getIdempotent() {
        return idempotent;
    }

    public void setIdempotent(Idempotent idempotent) {
        this.idempotent = idempotent == null ? new Idempotent() : idempotent;
    }

    public Forwarding getForwarding() {
        return forwarding;
    }

    public void setForwarding(Forwarding forwarding) {
        this.forwarding = forwarding == null ? new Forwarding() : forwarding;
    }

    public Security getSecurity() {
        return security;
    }

    public void setSecurity(Security security) {
        this.security = security == null ? new Security() : security;
    }

    public Client getClient() {
        return client;
    }

    public void setClient(Client client) {
        this.client = client == null ? new Client() : client;
    }

    /**
     * 反向代理与身份请求头信任配置（{@code chaos.web.reactive.forwarding.*}）。
     */
    public static class Forwarding {

        /**
         * 可信反向代理（网关、负载均衡）地址列表，支持单个 IP 或 CIDR，例如 {@code 10.0.0.0/8}。
         */
        @NotNull(message = "chaos.web.reactive.forwarding.trusted-proxies must not be null")
        private List<String> trustedProxies = new ArrayList<>();

        /**
         * 是否采信可信代理透传的身份请求头（{@code X-Tenant-Id}、{@code X-User-Id}）。默认 {@code false}。
         */
        private boolean trustIdentityHeaders = false;

        /**
         * 是否无条件信任入站 {@code X-Gray-Tag} 灰度请求头（即使直连对端未配置在 {@code trusted-proxies} 中）。
         */
        private boolean trustGrayHeader = false;

        public List<String> getTrustedProxies() {
            return trustedProxies;
        }

        public void setTrustedProxies(List<String> trustedProxies) {
            this.trustedProxies = trustedProxies == null ? new ArrayList<>() : trustedProxies;
        }

        public boolean isTrustIdentityHeaders() {
            return trustIdentityHeaders;
        }

        public void setTrustIdentityHeaders(boolean trustIdentityHeaders) {
            this.trustIdentityHeaders = trustIdentityHeaders;
        }

        public boolean isTrustGrayHeader() {
            return trustGrayHeader;
        }

        public void setTrustGrayHeader(boolean trustGrayHeader) {
            this.trustGrayHeader = trustGrayHeader;
        }
    }

    /**
     * 响应式全局限流配置。
     */
    public static class RateLimit {

        /**
         * 是否启用响应式全局限流过滤器。
         */
        private boolean enabled = true;

        /**
         * 默认每秒允许请求数。
         */
        @Min(value = 1, message = "chaos.web.reactive.rate-limit.default-permits-per-second must be >= 1")
        private int defaultPermitsPerSecond = 100;

        /**
         * 内存限流器保留的最大 key 数量。
         */
        @Min(value = 1, message = "chaos.web.reactive.rate-limit.max-local-keys must be >= 1")
        private int maxLocalKeys = 10_000;

        /**
         * Redis 等远端限流器故障时是否放行。
         */
        private boolean failOpen = true;

        /**
         * 跳过限流的 Ant 路径列表。
         */
        @NotNull(message = "chaos.web.reactive.rate-limit.skip-paths must not be null")
        private List<String> skipPaths = new ArrayList<>(List.of("/actuator/health/**"));

        /**
         * 响应式限流 Redis key 前缀。
         */
        @NotBlank(message = "chaos.web.reactive.rate-limit.key-prefix must not be blank")
        private String keyPrefix = "chaos:web-reactive:rate-limit:";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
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

        public boolean isFailOpen() {
            return failOpen;
        }

        public void setFailOpen(boolean failOpen) {
            this.failOpen = failOpen;
        }

        public List<String> getSkipPaths() {
            return skipPaths;
        }

        public void setSkipPaths(List<String> skipPaths) {
            this.skipPaths = skipPaths == null ? new ArrayList<>() : skipPaths;
        }

        public String getKeyPrefix() {
            return keyPrefix;
        }

        public void setKeyPrefix(String keyPrefix) {
            this.keyPrefix = (keyPrefix == null || keyPrefix.isBlank())
                    ? "chaos:web-reactive:rate-limit:"
                    : keyPrefix;
        }
    }

    /**
     * 响应式请求幂等校验配置。
     */
    public static class Idempotent {

        /**
         * 是否启用基于请求头的响应式幂等拦截（仅当请求携带幂等头时校验）。
         */
        private boolean enabled = true;

        /**
         * 携带客户端幂等请求键的 HTTP 请求头名。
         */
        @NotBlank(message = "chaos.web.reactive.idempotent.header-name must not be blank")
        private String headerName = "Idempotency-Key";

        /**
         * 幂等键占用锁定的默认存活时间。
         */
        @NotNull(message = "chaos.web.reactive.idempotent.ttl must not be null")
        private Duration ttl = Duration.ofMinutes(10);

        /**
         * 内存幂等仓储保留的最大 key 数量。
         */
        @Min(value = 1, message = "chaos.web.reactive.idempotent.max-local-keys must be >= 1")
        private int maxLocalKeys = 10_000;

        /**
         * 需要检查幂等请求头的 HTTP 方法列表。
         */
        @NotNull(message = "chaos.web.reactive.idempotent.methods must not be null")
        private List<String> methods = new ArrayList<>(List.of("POST", "PUT", "PATCH", "DELETE"));

        /**
         * 响应式幂等 Redis key 前缀。
         */
        @NotBlank(message = "chaos.web.reactive.idempotent.key-prefix must not be blank")
        private String keyPrefix = "chaos:web-reactive:idempotent:";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getHeaderName() {
            return headerName;
        }

        public void setHeaderName(String headerName) {
            this.headerName = (headerName == null || headerName.isBlank()) ? "Idempotency-Key" : headerName;
        }

        public Duration getTtl() {
            return ttl;
        }

        public void setTtl(Duration ttl) {
            this.ttl = ttl == null ? Duration.ofMinutes(10) : ttl;
        }

        public int getMaxLocalKeys() {
            return maxLocalKeys;
        }

        public void setMaxLocalKeys(int maxLocalKeys) {
            this.maxLocalKeys = maxLocalKeys;
        }

        public List<String> getMethods() {
            return methods;
        }

        public void setMethods(List<String> methods) {
            this.methods = methods == null ? new ArrayList<>() : methods;
        }

        public String getKeyPrefix() {
            return keyPrefix;
        }

        public void setKeyPrefix(String keyPrefix) {
            this.keyPrefix = (keyPrefix == null || keyPrefix.isBlank())
                    ? "chaos:web-reactive:idempotent:"
                    : keyPrefix;
        }
    }

    /**
     * 响应式资源服务器 Bearer 令牌认证配置（{@code chaos.web.reactive.security.*}）。
     */
    public static class Security {

        /**
         * 是否在响应式服务中启用 Bearer 资源服务器认证过滤器，默认关闭。
         */
        private boolean enabled = false;

        /**
         * 令牌校验模式：JWT 自包含令牌验签或 OPAQUE 远程内省。
         */
        @NotNull(message = "chaos.web.reactive.security.token-type must not be null")
        private TokenType tokenType = TokenType.JWT;

        /**
         * 允许匿名访问的路径模式（Ant 风格）。
         */
        @NotNull(message = "chaos.web.reactive.security.permit-all must not be null")
        private List<String> permitAll = new ArrayList<>(List.of("/actuator/health/**"));

        /**
         * JWT 验签与黑名单撤销校验配置。
         */
        @Valid
        @NotNull(message = "chaos.web.reactive.security.jwt must not be null")
        private Jwt jwt = new Jwt();

        /**
         * Opaque Token 内省配置。
         */
        @Valid
        @NotNull(message = "chaos.web.reactive.security.opaque-token must not be null")
        private OpaqueToken opaqueToken = new OpaqueToken();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public TokenType getTokenType() {
            return tokenType;
        }

        public void setTokenType(TokenType tokenType) {
            this.tokenType = tokenType == null ? TokenType.JWT : tokenType;
        }

        public List<String> getPermitAll() {
            return permitAll;
        }

        public void setPermitAll(List<String> permitAll) {
            this.permitAll = permitAll == null ? new ArrayList<>() : permitAll;
        }

        public Jwt getJwt() {
            return jwt;
        }

        public void setJwt(Jwt jwt) {
            this.jwt = jwt == null ? new Jwt() : jwt;
        }

        public OpaqueToken getOpaqueToken() {
            return opaqueToken;
        }

        public void setOpaqueToken(OpaqueToken opaqueToken) {
            this.opaqueToken = opaqueToken == null ? new OpaqueToken() : opaqueToken;
        }
    }

    /**
     * 响应式资源服务器令牌模式。
     */
    public enum TokenType {
        /**
         * JWT 自包含令牌。
         */
        JWT,
        /**
         * OAuth2 Opaque / Reference 令牌。
         */
        OPAQUE
    }

    /**
     * 响应式 JWT 验签与撤销检查配置。
     */
    public static class Jwt {

        /**
         * 授权服务器 JWKS 公钥端点地址。
         */
        private String jwkSetUri;

        /**
         * 期望的签发方标识（{@code iss} claim），非空时强制校验。
         */
        private String issuerUri;

        /**
         * 期望的受众列表（{@code aud} claim），非空时要求至少命中一个。
         */
        @NotNull(message = "chaos.web.reactive.security.jwt.audiences must not be null")
        private List<String> audiences = new ArrayList<>();

        /**
         * 允许的 JWS 签名算法白名单。
         */
        @NotNull(message = "chaos.web.reactive.security.jwt.jws-algorithms must not be null")
        private List<String> jwsAlgorithms = new ArrayList<>(List.of("RS256"));

        /**
         * 令牌时间戳校验允许的时钟偏移。
         */
        @NotNull(message = "chaos.web.reactive.security.jwt.clock-skew must not be null")
        private Duration clockSkew = Duration.ofSeconds(60);

        /**
         * 是否开启 JWT 黑名单撤销检查。
         */
        private boolean revocationCheckEnabled = true;

        /**
         * 撤销存储故障时是否降级放行（默认 {@code false} fail-closed 返回 503）。
         */
        private boolean revocationFailOpen = false;

        public String getJwkSetUri() {
            return jwkSetUri;
        }

        public void setJwkSetUri(String jwkSetUri) {
            this.jwkSetUri = jwkSetUri;
        }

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
            this.jwsAlgorithms = jwsAlgorithms == null ? new ArrayList<>(List.of("RS256")) : jwsAlgorithms;
        }

        public Duration getClockSkew() {
            return clockSkew;
        }

        public void setClockSkew(Duration clockSkew) {
            this.clockSkew = clockSkew == null ? Duration.ofSeconds(60) : clockSkew;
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
    }

    /**
     * 响应式 Opaque Token 内省配置。
     */
    public static class OpaqueToken {

        /**
         * 授权服务器 introspection 端点地址。
         */
        private String introspectionUri;

        /**
         * OAuth2 客户端 ID。
         */
        private String clientId;

        /**
         * OAuth2 客户端密钥。
         */
        private String clientSecret;

        /**
         * 内省成功结果的本地缓存时长。
         */
        @NotNull(message = "chaos.web.reactive.security.opaque-token.cache-ttl must not be null")
        private Duration cacheTtl = Duration.ofSeconds(30);

        /**
         * 内省本地缓存最大条目数。
         */
        @Min(value = 1, message = "chaos.web.reactive.security.opaque-token.cache-max-size must be >= 1")
        private int cacheMaxSize = 10_000;

        /**
         * 单次远程内省超时时间。
         */
        @NotNull(message = "chaos.web.reactive.security.opaque-token.timeout must not be null")
        private Duration timeout = Duration.ofSeconds(3);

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

        public Duration getCacheTtl() {
            return cacheTtl;
        }

        public void setCacheTtl(Duration cacheTtl) {
            this.cacheTtl = cacheTtl == null ? Duration.ofSeconds(30) : cacheTtl;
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
            this.timeout = timeout == null ? Duration.ofSeconds(3) : timeout;
        }
    }

    /**
     * 响应式出站 {@code WebClient} 治理配置（{@code chaos.web.reactive.client.*}）。
     */
    public static class Client {

        /**
         * 是否自动为 {@code WebClient.Builder} 挂载上下文请求头透传与弹性治理过滤器。
         */
        private boolean enabled = true;

        /**
         * 存在 Spring Cloud LoadBalancer 时是否自动提供受治理的 {@code @LoadBalanced WebClient.Builder}。
         */
        private boolean loadBalancedEnabled = true;

        /**
         * 出站调用熔断、并发舱壁与超时预算配置。
         */
        @Valid
        @NotNull(message = "chaos.web.reactive.client.resilience must not be null")
        private Resilience resilience = new Resilience();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isLoadBalancedEnabled() {
            return loadBalancedEnabled;
        }

        public void setLoadBalancedEnabled(boolean loadBalancedEnabled) {
            this.loadBalancedEnabled = loadBalancedEnabled;
        }

        public Resilience getResilience() {
            return resilience;
        }

        public void setResilience(Resilience resilience) {
            this.resilience = resilience == null ? new Resilience() : resilience;
        }
    }

    /**
     * 响应式 {@code WebClient} 断路器、并发舱壁与调用超时策略。
     */
    public static class Resilience {

        /**
         * 是否启用出站熔断与舱壁保护。
         */
        private boolean enabled = true;

        /**
         * 触发熔断的失败率百分比（1..100）。
         */
        @Min(value = 1, message = "chaos.web.reactive.client.resilience.failure-rate-threshold-pct must be >= 1")
        @Max(value = 100, message = "chaos.web.reactive.client.resilience.failure-rate-threshold-pct must be <= 100")
        private int failureRateThresholdPct = 50;

        /**
         * 滑动窗口样本数。
         */
        @Min(value = 1, message = "chaos.web.reactive.client.resilience.sliding-window-size must be >= 1")
        private int slidingWindowSize = 20;

        /**
         * 最小调用次数阈值。
         */
        @Min(value = 1, message = "chaos.web.reactive.client.resilience.minimum-number-of-calls must be >= 1")
        private int minimumNumberOfCalls = 10;

        /**
         * 断路器打开后的冷却时间。
         */
        @NotNull(message = "chaos.web.reactive.client.resilience.wait-duration-in-open-state must not be null")
        private Duration waitDurationInOpenState = Duration.ofSeconds(15);

        /**
         * 半开态允许的探测请求数。
         */
        @Min(value = 1, message = "chaos.web.reactive.client.resilience.permitted-number-of-calls-in-half-open-state must be >= 1")
        private int permittedNumberOfCallsInHalfOpenState = 5;

        /**
         * 单目标服务并发舱壁上限（0 表示不限制并发）。
         */
        @Min(value = 0, message = "chaos.web.reactive.client.resilience.max-concurrent-calls must be >= 0")
        private int maxConcurrentCalls = 0;

        /**
         * 单次调用超时预算（为空表示不额外覆盖底层客户端超时）。
         */
        private Duration callTimeout;

        /**
         * 转换为内核 {@link ResiliencePolicy}。
         *
         * @return 不可变弹性策略
         */
        public ResiliencePolicy toPolicy() {
            return new ResiliencePolicy(
                    failureRateThresholdPct,
                    slidingWindowSize,
                    minimumNumberOfCalls,
                    waitDurationInOpenState,
                    permittedNumberOfCallsInHalfOpenState,
                    maxConcurrentCalls,
                    callTimeout);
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
    }
}
