package com.chaos.web.reactive.config;

import jakarta.validation.constraints.Max;
import com.chaos.web.reactive.xss.ReactiveXssMode;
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
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/**
 * WebFlux 响应式业务服务的 Web 配置属性。
 *
 * <p>与 Servlet 栈的 {@code ChaosWebProperties} 共用 {@code chaos.web.*} 前缀：一个应用只会运行一套 Web 栈，
 * 两个栈的同名配置项含义与默认值保持一致。只有 Servlet 栈支持的配置项（如 {@code i18n}、{@code open-api}）
 * 不在本类中；令牌认证见 {@code chaos.security.*}，出站调用见 {@code chaos.cloud.*} 与 {@code chaos.resilience.*}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.web")
public class ChaosWebReactiveProperties {

    /**
     * 是否自动将控制器非 {@code ApiResult} 返回值包装为统一 {@code ApiResult}。
     */
    private boolean responseWrapEnabled = true;

    /**
     * 跳过统一响应自动包装的请求路径模式（Ant 风格）。
     */
    @NotNull(message = "chaos.web.response-wrap-exclude-paths must not be null")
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
     * 是否启用输入端 XSS 处理（处理策略见 {@code xss-mode}；WebFlux 栈同时输出基础安全响应头）。
     *
     * <p>未配置时按运行栈取默认值：Servlet 为 {@code false}（输入端转义会污染入库数据且无法覆盖 JSON 请求体，
     * 推荐在输出端按上下文编码），WebFlux 为 {@code true}（拒绝模式只拦截可疑查询参数，不改写数据）。</p>
     */
    private Boolean xssEnabled;

    /**
     * 输入端 XSS 处理策略：REJECT 检测查询参数中的 HTML 标签、事件属性与脚本伪协议并返回 400；
     * ESCAPE 对查询参数、表单参数与非协议请求头做 HTML 转义。未配置时 Servlet 为 ESCAPE、WebFlux 为 REJECT；
     * Servlet 栈只支持 ESCAPE，配置 REJECT 会在启动时报错。
     */
    private ReactiveXssMode xssMode;

    /**
     * 是否把超过 JavaScript 安全整数范围（{@code ±(2^53 - 1)}）的 Long 序列化为字符串，避免前端精度丢失。
     *
     * <p>默认开启（Servlet 与 WebFlux 一致，自 4.2.0 起）：雪花 ID 等大整数以字符串输出，范围内的数值仍是数字。
     * 需要保持旧 JSON 契约（大 Long 输出为数字）时显式配置 {@code false}。</p>
     */
    private Boolean safeLongSerialization;

    /**
     * 是否在 JSON 反序列化时拒绝缺失或 {@code null} 的 Java 原生类型字段（{@code boolean}/{@code int}/{@code long}）。
     *
     * <p>默认关闭（Servlet 与 WebFlux 一致，自 4.3.0 起）以兼容 Jackson 2 与既有 JSON 契约；
     * 需要严格校验时显式配置 {@code true} 或通过 {@code spring.jackson.deserialization.fail-on-null-for-primitives} 覆盖。</p>
     *
     * @since 4.3.0
     */
    private Boolean failOnNullForPrimitives;

    /**
     * 响应式限流配置。
     */
    @Valid
    @NotNull(message = "chaos.web.rate-limit must not be null")
    private RateLimit rateLimit = new RateLimit();

    /**
     * 响应式幂等防重配置。
     */
    @Valid
    @NotNull(message = "chaos.web.idempotent must not be null")
    private Idempotent idempotent = new Idempotent();

    /**
     * 反向代理与身份请求头信任配置。
     */
    @Valid
    @NotNull(message = "chaos.web.forwarding must not be null")
    private Forwarding forwarding = new Forwarding();

    /**
     * 服务端推送（SSE）配置。
     */
    @Valid
    @NotNull(message = "chaos.web.push must not be null")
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
    @NotNull(message = "chaos.web.dict must not be null")
    private Dict dict = new Dict();

    public Dict getDict() {
        return dict;
    }

    public void setDict(Dict dict) {
        this.dict = dict == null ? new Dict() : dict;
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

    public Boolean getXssEnabled() {
        return xssEnabled;
    }

    public void setXssEnabled(Boolean xssEnabled) {
        this.xssEnabled = xssEnabled;
    }

    /**
     * WebFlux 栈实际生效的 XSS 开关（未配置时为 {@code true}）。
     */
    public boolean xssProcessingEnabled() {
        return xssEnabled == null || xssEnabled;
    }

    public ReactiveXssMode getXssMode() {
        return xssMode;
    }

    public void setXssMode(ReactiveXssMode xssMode) {
        this.xssMode = xssMode;
    }

    /**
     * WebFlux 栈实际生效的 XSS 处理策略（未配置时为 REJECT）。
     */
    public ReactiveXssMode effectiveXssMode() {
        return xssMode == null ? ReactiveXssMode.REJECT : xssMode;
    }

    public Boolean getSafeLongSerialization() {
        return safeLongSerialization;
    }

    public void setSafeLongSerialization(Boolean safeLongSerialization) {
        this.safeLongSerialization = safeLongSerialization;
    }

    /**
     * WebFlux 栈实际生效的大 Long 序列化开关（未配置时为 {@code true}）。
     */
    public boolean safeLongSerializationEnabled() {
        return safeLongSerialization == null || safeLongSerialization;
    }

    public Boolean getFailOnNullForPrimitives() {
        return failOnNullForPrimitives;
    }

    public void setFailOnNullForPrimitives(Boolean failOnNullForPrimitives) {
        this.failOnNullForPrimitives = failOnNullForPrimitives;
    }

    /**
     * WebFlux 栈实际生效的原生类型 null 反序列化失败开关（未配置时为 {@code false}）。
     *
     * @since 4.3.0
     */
    public boolean failOnNullForPrimitivesEnabled() {
        return Boolean.TRUE.equals(failOnNullForPrimitives);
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


    /**
     * 业务错误码到 HTTP 状态码的约定式映射，规则与 Servlet 栈一致。
     */
    @Valid
    @NotNull(message = "chaos.web.error-status must not be null")
    private ErrorStatus errorStatus = new ErrorStatus();

    public ErrorStatus getErrorStatus() {
        return errorStatus;
    }

    public void setErrorStatus(ErrorStatus errorStatus) {
        this.errorStatus = errorStatus == null ? new ErrorStatus() : errorStatus;
    }

    /**
     * 代理转发与身份透传信任配置。
     */
    public static class Forwarding {

        /**
         * 可信反向代理（网关、负载均衡）地址列表，支持单个 IP 或 CIDR，例如 {@code 10.0.0.0/8}。
         */
        @NotNull(message = "chaos.web.forwarding.trusted-proxies must not be null")
        private List<String> trustedProxies = new ArrayList<>();

        /**
         * 是否采信可信代理透传的身份请求头（{@code X-Tenant-Id}、{@code X-User-Id}）。默认 {@code false}。
         */
        private boolean trustIdentityHeaders = false;

        /**
         * 是否无条件信任入站 {@code X-Gray-Tag} 灰度请求头（即使直连对端未配置在 {@code trusted-proxies} 中）。
         */
        private boolean trustGrayHeader = false;

        /**
         * 是否无条件接受入站 tracestate / baggage 请求头。默认 false：只接受 trusted-proxies 中的对端传入的值，
         * 其余来源的值丢弃后不再向下游转发。服务间直连且没有配置 trusted-proxies 时，按需开启或把对端网段加入 trusted-proxies。
         */
        private boolean trustBaggageHeaders = false;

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

        public boolean isTrustBaggageHeaders() {
            return trustBaggageHeaders;
        }

        public void setTrustBaggageHeaders(boolean trustBaggageHeaders) {
            this.trustBaggageHeaders = trustBaggageHeaders;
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
         * 是否启用限流：Servlet 栈按 {@code mode} 拦截，WebFlux 栈对所有未排除路径按默认阈值限流。
         */
        private boolean enabled = true;

        /**
         * 默认每秒许可数，在 {@code @RateLimit} 未指定阈值或按全局方式限流时生效。
         */
        @Min(value = 1, message = "chaos.web.rate-limit.default-permits-per-second must be >= 1")
        private int defaultPermitsPerSecond = 100;

        /**
         * 默认内存限流器最多保留的 key 数。
         */
        @Min(value = 1, message = "chaos.web.rate-limit.max-local-keys must be >= 1")
        private int maxLocalKeys = 10_000;

        /**
         * 底层限流存储（如 Redis）异常时是否降级放行。默认拒绝（返回 429）：放行意味着打挂 Redis 就能关掉防刷。
         * 4.4.0 之前默认放行；只读接口可以用 @RateLimit(onError = ALLOW) 单独放行。
         */
        private boolean failOpen = false;

        /**
         * 不参与限流的路径模式（Ant 风格），例如健康检查、OpenAPI 与错误页。
         */
        @NotNull(message = "chaos.web.rate-limit.exclude-paths must not be null")
        private List<String> excludePaths = new ArrayList<>(List.of(
                "/actuator/**", "/v3/api-docs/**", "/swagger-ui/**", "/error"));

        /**
         * WebFlux 栈原生 Reactive Redis 限流器的 key 前缀（Servlet 栈的限流 key 由 chaos-redis 限流器决定）。
         */
        @NotBlank(message = "chaos.web.rate-limit.key-prefix must not be blank")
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

        public List<String> getExcludePaths() {
            return excludePaths;
        }

        public void setExcludePaths(List<String> excludePaths) {
            this.excludePaths = excludePaths == null ? new ArrayList<>() : excludePaths;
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
         * 是否启用请求幂等校验：Servlet 栈校验标注 {@code @Idempotent} 的接口，WebFlux 栈校验携带幂等请求头的写请求。
         */
        private boolean enabled = true;

        /**
         * 携带客户端幂等请求键的 HTTP 请求头名。
         */
        @NotBlank(message = "chaos.web.idempotent.header-name must not be blank")
        private String headerName = "Idempotency-Key";

        /**
         * 幂等 key 保留时间。
         */
        @NotNull(message = "chaos.web.idempotent.ttl must not be null")
        private Duration ttl = Duration.ofMinutes(5);

        /**
         * 默认内存幂等仓储最多保留的 key 数。
         */
        @Min(value = 1, message = "chaos.web.idempotent.max-local-keys must be >= 1")
        private int maxLocalKeys = 10_000;

        /**
         * 需要做幂等校验的 HTTP 方法列表，不在列表中的请求直接放行。
         */
        @NotNull(message = "chaos.web.idempotent.methods must not be null")
        private List<String> methods = new ArrayList<>(List.of("POST", "PUT", "PATCH", "DELETE"));

        /**
         * WebFlux 栈原生 Reactive Redis 幂等仓储的 key 前缀（Servlet 栈的幂等 key 由 chaos-redis 仓储决定）。
         */
        @NotBlank(message = "chaos.web.idempotent.key-prefix must not be blank")
        private String keyPrefix = "chaos:web-reactive:idempotent:";

        /**
         * 是否校验请求载荷指纹（查询串、表单参数与最多 64 KiB 请求体前缀的 SHA-256），默认关闭。开启后同一幂等键携带
         * 不同载荷再次提交返回 422（COMMON_IDEMPOTENT_PAYLOAD_MISMATCH），而不是作为重复请求返回 409 或回放。
         */
        private boolean includePayloadDigest = false;

        /**
         * 开启载荷指纹时请求体的最大摘要长度。指纹覆盖完整请求体，不做截断：超过该大小的幂等请求直接返回 413
         * （COMMON_PAYLOAD_TOO_LARGE），而不是只对前缀求摘要后把不同载荷误判为同一请求。请求体在校验前会整段缓存在内存中。
         */
        @NotNull(message = "chaos.web.idempotent.max-payload-digest-size must not be null")
        private DataSize maxPayloadDigestSize = DataSize.ofMegabytes(1);

        /**
         * 重复请求响应回放配置。
         */
        @Valid
        @NotNull(message = "chaos.web.idempotent.replay must not be null")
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
            this.ttl = ttl == null ? Duration.ofMinutes(5) : ttl;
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

        public DataSize getMaxPayloadDigestSize() {
            return maxPayloadDigestSize;
        }

        public void setMaxPayloadDigestSize(DataSize maxPayloadDigestSize) {
            this.maxPayloadDigestSize = maxPayloadDigestSize == null ? DataSize.ofMegabytes(1) : maxPayloadDigestSize;
        }

        /**
         * 返回限定在 int 范围内的最大摘要字节数。
         *
         * @return 最大摘要字节数，至少 1
         */
        public int maxPayloadDigestBytes() {
            long bytes = maxPayloadDigestSize.toBytes();
            return (int) Math.max(1L, Math.min(bytes, Integer.MAX_VALUE - 8L));
        }
    }









    /**
     * 响应式幂等响应回放配置。
     */
    public static class Replay {

        /**
         * 是否回放首次响应；默认关闭，重复请求返回 409。开启后重复请求直接返回首次执行的状态码与响应体，
         * 并带上 {@code Idempotency-Replayed: true} 响应头。
         */
        private boolean enabled = false;

        /**
         * 单次响应体最大缓存大小，超过则不保存快照，该 key 的重复请求退回 409。
         */
        @NotNull(message = "chaos.web.idempotent.replay.max-body-size must not be null")
        private DataSize maxBodySize = DataSize.ofKilobytes(64);

        /**
         * 需要一并回放的响应头。
         */
        @NotNull(message = "chaos.web.idempotent.replay.stored-headers must not be null")
        private List<String> storedHeaders = new ArrayList<>(List.of("Location"));

        /**
         * 内存响应快照存储最多保留的条数，仅在没有 Redis 实现时生效。
         */
        @Min(value = 1, message = "chaos.web.idempotent.replay.max-local-records must be positive")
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
        @NotNull(message = "chaos.web.push.connection-timeout must not be null")
        private Duration connectionTimeout = Duration.ofMinutes(30);

        /**
         * 心跳间隔，应小于网关、Nginx、负载均衡的空闲超时。
         */
        @NotNull(message = "chaos.web.push.heartbeat-interval must not be null")
        private Duration heartbeatInterval = Duration.ofSeconds(25);

        /**
         * 同一用户在本实例上的最大连接数，超过时关闭最早的连接。
         */
        @Min(value = 1, message = "chaos.web.push.max-connections-per-user must be positive")
        private int maxConnectionsPerUser = 5;

        /**
         * 本实例最大连接数，超出时返回 429。
         */
        @Min(value = 1, message = "chaos.web.push.max-total-connections must be positive")
        private int maxTotalConnections = 10_000;

        /**
         * 一次性连接票据的有效期。
         */
        @NotNull(message = "chaos.web.push.ticket-ttl must not be null")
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

    /**
     * 业务错误码到 HTTP 状态码的约定式映射配置。
     */
    public static class ErrorStatus {

        /**
         * 是否自动注册基于前缀与后缀约定的 {@code ErrorCodeHttpStatusMapper}。
         */
        private boolean enabled = false;

        /**
         * 归属本服务的业务错误码前缀列表（例如 {@code COMMON_}、{@code REPORT_}）；未匹配前缀的错误码交由框架默认规则处理。
         */
        private List<String> prefixes = new ArrayList<>();

        /**
         * 精确错误码到 HTTP 状态码（400-599）的覆写映射，优先级最高；
         * YAML 中包含大写与下划线的键名建议使用方括号包裹（如 {@code "[ORDER_STAGE_FORBIDDEN]": 409}）。
         */
        private Map<String, Integer> exactStatuses = new LinkedHashMap<>();

        /**
         * 自定义错误码后缀到 HTTP 状态码（400-599）的覆写映射，优先于内置后缀约定（按后缀长度降序匹配）；
         * YAML 中包含前导下划线的键名建议使用方括号包裹（如 {@code "[_LIMIT_EXCEEDED]": 413}）。
         */
        private Map<String, Integer> suffixStatuses = new LinkedHashMap<>();

        /**
         * 命中前缀但未匹配任何精确或后缀规则时的默认 HTTP 状态码，默认 400。
         */
        @Min(value = 400, message = "chaos.web.error-status.default-status must be between 400 and 599")
        @Max(value = 599, message = "chaos.web.error-status.default-status must be between 400 and 599")
        private int defaultStatus = 400;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public List<String> getPrefixes() {
            return prefixes;
        }

        public void setPrefixes(List<String> prefixes) {
            this.prefixes = prefixes == null ? new ArrayList<>() : new ArrayList<>(prefixes);
        }

        public Map<String, Integer> getExactStatuses() {
            return exactStatuses;
        }

        public void setExactStatuses(Map<String, Integer> exactStatuses) {
            this.exactStatuses = exactStatuses == null ? new LinkedHashMap<>() : new LinkedHashMap<>(exactStatuses);
        }

        public Map<String, Integer> getSuffixStatuses() {
            return suffixStatuses;
        }

        public void setSuffixStatuses(Map<String, Integer> suffixStatuses) {
            this.suffixStatuses = suffixStatuses == null ? new LinkedHashMap<>() : new LinkedHashMap<>(suffixStatuses);
        }

        public int getDefaultStatus() {
            return defaultStatus;
        }

        public void setDefaultStatus(int defaultStatus) {
            this.defaultStatus = defaultStatus;
        }
    }
}
