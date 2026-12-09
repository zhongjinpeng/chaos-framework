package com.chaos.web.reactive.config;

import com.chaos.core.resilience.ResiliencePolicy;
import com.chaos.web.reactive.xss.ReactiveXssMode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;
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
     * 是否启用基础安全响应头与输入端 XSS 处理（处理策略见 {@code xss-mode}）。
     */
    private boolean xssEnabled = true;

    /**
     * 输入端 XSS 处理策略：REJECT 检测查询参数中的 HTML 标签、事件属性与脚本伪协议并返回 400（默认）；
     * ESCAPE 与 Servlet 栈 chaos.web.xss-enabled 一致，对查询参数、表单参数与非协议请求头做 HTML 转义。
     */
    private ReactiveXssMode xssMode = ReactiveXssMode.REJECT;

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

    /**
     * 响应式 JSON 序列化配置。
     */
    @Valid
    @NotNull(message = "chaos.web.reactive.jackson must not be null")
    private Jackson jackson = new Jackson();

    /**
     * 服务端推送（SSE）配置。
     */
    @Valid
    @NotNull(message = "chaos.web.reactive.push must not be null")
    private Push push = new Push();

    public Push getPush() {
        return push;
    }

    public void setPush(Push push) {
        this.push = push == null ? new Push() : push;
    }

    /**
     * 字典与枚举翻译配置。
     */
    @NotNull(message = "chaos.web.reactive.dict must not be null")
    private Dict dict = new Dict();

    public Dict getDict() {
        return dict;
    }

    public void setDict(Dict dict) {
        this.dict = dict == null ? new Dict() : dict;
    }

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

    public ReactiveXssMode getXssMode() {
        return xssMode;
    }

    public void setXssMode(ReactiveXssMode xssMode) {
        this.xssMode = xssMode == null ? ReactiveXssMode.REJECT : xssMode;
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

    public Jackson getJackson() {
        return jackson;
    }

    public void setJackson(Jackson jackson) {
        this.jackson = jackson == null ? new Jackson() : jackson;
    }

    /**
     * 响应式 Jackson 序列化增强配置（{@code chaos.web.reactive.jackson.*}）。
     */
    public static class Jackson {

        /**
         * 是否将超出 JavaScript 安全整数范围（{@code ±(2^53 - 1)}）的大 {@code Long} 序列化为字符串，避免前端精度丢失。默认 {@code true}。
         */
        private boolean longToString = true;

        public boolean isLongToString() {
            return longToString;
        }

        public void setLongToString(boolean longToString) {
            this.longToString = longToString;
        }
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

        /**
         * 是否校验请求载荷指纹（查询串、表单参数与最多 64 KiB 请求体前缀的 SHA-256），默认关闭。开启后同一幂等键携带
         * 不同载荷再次提交返回 422（COMMON_IDEMPOTENT_PAYLOAD_MISMATCH），而不是作为重复请求返回 409 或回放。
         */
        private boolean includePayloadDigest = false;

        /**
         * 重复请求回放首次响应的配置。
         */
        @Valid
        @NotNull(message = "chaos.web.reactive.idempotent.replay must not be null")
        private Replay replay = new Replay();

        public Replay getReplay() {
            return replay;
        }

        public void setReplay(Replay replay) {
            this.replay = replay == null ? new Replay() : replay;
        }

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

        public boolean isIncludePayloadDigest() {
            return includePayloadDigest;
        }

        public void setIncludePayloadDigest(boolean includePayloadDigest) {
            this.includePayloadDigest = includePayloadDigest;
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

        /**
         * 服务间调用令牌配置，只作用于 {@code @LoadBalanced WebClient.Builder}。
         */
        @Valid
        @NotNull(message = "chaos.web.reactive.client.service-token must not be null")
        private ServiceToken serviceToken = new ServiceToken();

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

        public ServiceToken getServiceToken() {
            return serviceToken;
        }

        public void setServiceToken(ServiceToken serviceToken) {
            this.serviceToken = serviceToken == null ? new ServiceToken() : serviceToken;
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

    /**
     * 服务间调用令牌模式。
     */
    public enum ServiceTokenMode {
        /** 不附加令牌。 */
        NONE,
        /** 透传当前请求已认证的用户令牌。 */
        RELAY,
        /** 以本服务身份申请 {@code client_credentials} 令牌。 */
        CLIENT_CREDENTIALS
    }

    /**
     * 服务间调用令牌配置。
     */
    public static class ServiceToken {

        /**
         * 令牌模式：{@code none} 不附加；{@code relay} 透传当前用户令牌；{@code client-credentials} 申请本服务令牌。
         */
        @NotNull(message = "chaos.web.reactive.client.service-token.mode must not be null")
        private ServiceTokenMode mode = ServiceTokenMode.NONE;

        /**
         * 授权服务地址（不含 {@code /oauth2/token}），{@code client-credentials} 模式必填。
         */
        private String authServerUrl = "";

        /**
         * 服务客户端标识，{@code client-credentials} 模式必填。
         */
        private String clientId = "";

        /**
         * 服务客户端密钥，{@code client-credentials} 模式必填，应通过环境变量注入。
         */
        private String clientSecret = "";

        /**
         * 申请的 OAuth2 scope，多个以空格分隔；为空时由授权服务决定。
         */
        private String scope = "";

        public ServiceTokenMode getMode() {
            return mode;
        }

        public void setMode(ServiceTokenMode mode) {
            this.mode = mode;
        }

        public String getAuthServerUrl() {
            return authServerUrl;
        }

        public void setAuthServerUrl(String authServerUrl) {
            this.authServerUrl = authServerUrl == null ? "" : authServerUrl.trim();
        }

        public String getClientId() {
            return clientId;
        }

        public void setClientId(String clientId) {
            this.clientId = clientId == null ? "" : clientId.trim();
        }

        public String getClientSecret() {
            return clientSecret;
        }

        public void setClientSecret(String clientSecret) {
            this.clientSecret = clientSecret == null ? "" : clientSecret;
        }

        public String getScope() {
            return scope;
        }

        public void setScope(String scope) {
            this.scope = scope == null ? "" : scope.trim();
        }
    }

    /**
     * 响应式幂等响应回放配置。
     */
    public static class Replay {

        /**
         * 是否回放首次响应；默认关闭，重复请求返回 409。
         */
        private boolean enabled = false;

        /**
         * 单次响应体最大缓存大小，超过则不保存快照，该 key 的重复请求退回 409。
         */
        @NotNull(message = "chaos.web.reactive.idempotent.replay.max-body-size must not be null")
        private DataSize maxBodySize = DataSize.ofKilobytes(64);

        /**
         * 需要一并回放的响应头。
         */
        @NotNull(message = "chaos.web.reactive.idempotent.replay.stored-headers must not be null")
        private List<String> storedHeaders = new ArrayList<>(List.of("Location"));

        /**
         * 内存响应快照存储最多保留的条数，仅在没有 Redis 实现时生效。
         */
        @Min(value = 1, message = "chaos.web.reactive.idempotent.replay.max-local-records must be positive")
        private int maxLocalRecords = 1_000;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public DataSize getMaxBodySize() {
            return maxBodySize;
        }

        public void setMaxBodySize(DataSize maxBodySize) {
            this.maxBodySize = maxBodySize;
        }

        public List<String> getStoredHeaders() {
            return storedHeaders;
        }

        public void setStoredHeaders(List<String> storedHeaders) {
            this.storedHeaders = storedHeaders == null ? new ArrayList<>() : storedHeaders;
        }

        public int getMaxLocalRecords() {
            return maxLocalRecords;
        }

        public void setMaxLocalRecords(int maxLocalRecords) {
            this.maxLocalRecords = maxLocalRecords;
        }
    }

    /**
     * 响应式字典与枚举翻译配置。
     */
    public static class Dict {

        /**
         * 是否为标注 {@code @Dict} 的响应字段追加 {@code <字段名>Label}。
         */
        private boolean enabled = true;

        /**
         * 枚举字典：字典类型 → 实现 DictEnum 的枚举类全名，如 order_status: com.acme.order.OrderStatus。
         */
        private Map<String, String> enums = new LinkedHashMap<>();

        /**
         * 是否开放字典查询接口 GET /api/dicts/items?type=，供前端渲染选项；需要登录访问。
         */
        private boolean endpointEnabled = false;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Map<String, String> getEnums() {
            return enums;
        }

        public void setEnums(Map<String, String> enums) {
            this.enums = enums == null ? new LinkedHashMap<>() : enums;
        }

        public boolean isEndpointEnabled() {
            return endpointEnabled;
        }

        public void setEndpointEnabled(boolean endpointEnabled) {
            this.endpointEnabled = endpointEnabled;
        }
    }

    /**
     * 响应式服务端推送（SSE）配置。
     */
    public static class Push {

        /**
         * 是否开启 SSE 推送：注册 /api/push/connect、/api/push/tickets 与 ReactivePushService。多实例部署需要 chaos-redis-starter 转发消息。
         */
        private boolean enabled = false;

        /**
         * 单个连接的最长时长，到期后浏览器 EventSource 自动重连。
         */
        @NotNull(message = "chaos.web.reactive.push.connection-timeout must not be null")
        private Duration connectionTimeout = Duration.ofMinutes(30);

        /**
         * 心跳间隔，应小于网关、Nginx、负载均衡的空闲超时。
         */
        @NotNull(message = "chaos.web.reactive.push.heartbeat-interval must not be null")
        private Duration heartbeatInterval = Duration.ofSeconds(25);

        /**
         * 同一用户在本实例上的最大连接数，超过时关闭最早的连接。
         */
        @Min(value = 1, message = "chaos.web.reactive.push.max-connections-per-user must be positive")
        private int maxConnectionsPerUser = 5;

        /**
         * 本实例最大连接数，超出时返回 429。
         */
        @Min(value = 1, message = "chaos.web.reactive.push.max-total-connections must be positive")
        private int maxTotalConnections = 10_000;

        /**
         * 一次性连接票据的有效期。
         */
        @NotNull(message = "chaos.web.reactive.push.ticket-ttl must not be null")
        private Duration ticketTtl = Duration.ofSeconds(30);

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Duration getConnectionTimeout() {
            return connectionTimeout;
        }

        public void setConnectionTimeout(Duration connectionTimeout) {
            this.connectionTimeout = connectionTimeout;
        }

        public Duration getHeartbeatInterval() {
            return heartbeatInterval;
        }

        public void setHeartbeatInterval(Duration heartbeatInterval) {
            this.heartbeatInterval = heartbeatInterval;
        }

        public int getMaxConnectionsPerUser() {
            return maxConnectionsPerUser;
        }

        public void setMaxConnectionsPerUser(int maxConnectionsPerUser) {
            this.maxConnectionsPerUser = maxConnectionsPerUser;
        }

        public int getMaxTotalConnections() {
            return maxTotalConnections;
        }

        public void setMaxTotalConnections(int maxTotalConnections) {
            this.maxTotalConnections = maxTotalConnections;
        }

        public Duration getTicketTtl() {
            return ticketTtl;
        }

        public void setTicketTtl(Duration ticketTtl) {
            this.ticketTtl = ticketTtl;
        }
    }
}
