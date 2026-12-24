package com.chaos.web.config;

import com.chaos.web.xss.XssMode;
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
 * Web 模块配置属性。
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.web")
public class ChaosWebProperties {
    /**
     * 是否把超过 JavaScript 安全整数范围（{@code ±(2^53 - 1)}）的 Long 序列化为字符串，避免前端精度丢失。
     *
     * <p>默认开启（Servlet 与 WebFlux 一致，自 4.2.0 起）：雪花 ID 等大整数以字符串输出，范围内的数值仍是数字。
     * 需要保持旧 JSON 契约（大 Long 输出为数字）时显式配置 {@code false}。</p>
     */
    private Boolean safeLongSerialization;

    public Boolean getSafeLongSerialization() {
        return safeLongSerialization;
    }

    public void setSafeLongSerialization(Boolean safeLongSerialization) {
        this.safeLongSerialization = safeLongSerialization;
    }

    /**
     * 实际生效的大 Long 序列化开关（未配置时为 {@code true}）。
     */
    public boolean safeLongSerializationEnabled() {
        return safeLongSerialization == null || safeLongSerialization;
    }

    /**
     * 是否在 JSON 反序列化时拒绝缺失或 {@code null} 的 Java 原生类型字段（{@code boolean}/{@code int}/{@code long}）。
     *
     * <p>Jackson 3 将 {@code FAIL_ON_NULL_FOR_PRIMITIVES} 默认值由 Jackson 2 的 {@code false} 改为 {@code true}，
     * 会导致未显式传递可选原始字段的既有 HTTP JSON 契约反序列化失败。Chaos 默认将其关闭（{@code false}）以保持兼容；
     * 若需严格模式可显式配置 {@code chaos.web.fail-on-null-for-primitives=true} 或
     * {@code spring.jackson.deserialization.fail-on-null-for-primitives=true}。</p>
     *
     * @since 4.3.0
     */
    private Boolean failOnNullForPrimitives;

    public Boolean getFailOnNullForPrimitives() {
        return failOnNullForPrimitives;
    }

    public void setFailOnNullForPrimitives(Boolean failOnNullForPrimitives) {
        this.failOnNullForPrimitives = failOnNullForPrimitives;
    }

    /**
     * 实际生效的原生类型 null 反序列化失败开关（未配置时为 {@code false}）。
     *
     * @since 4.3.0
     */
    public boolean failOnNullForPrimitivesEnabled() {
        return Boolean.TRUE.equals(failOnNullForPrimitives);
    }


    /**
     * 是否启用统一响应包装。
     */
    private boolean responseWrapEnabled = true;

    /**
     * 跳过统一响应自动包装的请求路径模式（Ant 风格）。
     */
    @NotNull(message = "chaos.web.response-wrap-exclude-paths must not be null")
    private List<String> responseWrapExcludePaths = new ArrayList<>(
            List.of("/actuator/**", "/v3/api-docs/**", "/swagger-ui/**"));

    /**
     * 是否启用 trace 过滤器。
     */
    private boolean traceEnabled = true;

    /**
     * 是否输出请求耗时日志。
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
    private XssMode xssMode;

    /**
     * XSS 过滤排除路径（Ant 风格），匹配的路径不做 XSS 转义。
     */
    private List<String> xssExcludePaths = new ArrayList<>();

    /**
     * 限流配置。
     */
    @Valid
    @NotNull(message = "chaos.web.rate-limit must not be null")
    private RateLimit rateLimit = new RateLimit();

    /**
     * 幂等配置。
     */
    @Valid
    @NotNull(message = "chaos.web.idempotent must not be null")
    private Idempotent idempotent = new Idempotent();

    /**
     * 代理转发与身份透传信任配置。
     */
    @Valid
    @NotNull(message = "chaos.web.forwarding must not be null")
    private Forwarding forwarding = new Forwarding();

    /**
     * 错误文案国际化配置。
     */
    @Valid
    @NotNull(message = "chaos.web.i18n must not be null")
    private I18n i18n = new I18n();

    /**
     * Jackson 允许读取的最大字符串长度；非正数表示沿用 Jackson 默认值。
     */
    private int maxStringLength;

    /**
     * 默认 OpenAPI 分组配置。
     */
    @Valid
    @NotNull(message = "chaos.web.open-api must not be null")
    private OpenApi openApi = new OpenApi();

    /**
     * 字典翻译配置。
     */
    @Valid
    @NotNull(message = "chaos.web.dict must not be null")
    private Dict dict = new Dict();

    /**
     * 服务端推送（SSE）配置。
     */
    @Valid
    @NotNull(message = "chaos.web.push must not be null")
    private Push push = new Push();

    /**
     * 业务错误码到 HTTP 状态码的约定式映射配置。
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

    public Push getPush() {
        return push;
    }

    public void setPush(Push push) {
        this.push = push == null ? new Push() : push;
    }

    /**
     * 服务端推送（SSE）配置。
     */
    public static class Push {

        /**
         * 是否开启 SSE 推送：注册 GET /api/push/connect 与 PushService。多实例部署需要 chaos-redis-starter 转发消息。
         */
        private boolean enabled = false;

        /**
         * 单个连接的最长时长，到期后浏览器 EventSource 自动重连。
         */
        private Duration connectionTimeout = Duration.ofMinutes(30);

        /**
         * 心跳间隔，应小于网关、Nginx、负载均衡的空闲超时。
         */
        private Duration heartbeatInterval = Duration.ofSeconds(25);

        /**
         * 同一用户在本实例上的最大连接数（多个标签页），超过时关闭最早的连接。
         */
        @Min(value = 1, message = "chaos.web.push.max-connections-per-user must be positive")
        private int maxConnectionsPerUser = 5;

        /**
         * 本实例允许同时保持的全局最大 SSE 连接数，超出时拒绝新连接返回 429。
         */
        @Min(value = 1, message = "chaos.web.push.max-total-connections must be positive")
        private int maxTotalConnections = 10_000;

        /**
         * 一次性短期 SSE 连接票据（{@code POST /api/push/tickets}）的有效期。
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
            this.connectionTimeout = connectionTimeout == null ? Duration.ofMinutes(30) : connectionTimeout;
        }

        public Duration getHeartbeatInterval() {
            return heartbeatInterval;
        }

        public void setHeartbeatInterval(Duration heartbeatInterval) {
            this.heartbeatInterval = heartbeatInterval == null ? Duration.ofSeconds(25) : heartbeatInterval;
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
            this.ticketTtl = ticketTtl == null ? Duration.ofSeconds(30) : ticketTtl;
        }
    }

    public Dict getDict() {
        return dict;
    }

    public void setDict(Dict dict) {
        this.dict = dict == null ? new Dict() : dict;
    }

    /**
     * 字典翻译配置。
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

    public boolean isResponseWrapEnabled() {
        return responseWrapEnabled;
    }

    public void setResponseWrapEnabled(boolean responseWrapEnabled) {
        this.responseWrapEnabled = responseWrapEnabled;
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
     * Servlet 栈实际生效的 XSS 开关（未配置时为 {@code false}）。
     */
    public boolean xssProcessingEnabled() {
        return Boolean.TRUE.equals(xssEnabled);
    }

    public XssMode getXssMode() {
        return xssMode;
    }

    public void setXssMode(XssMode xssMode) {
        this.xssMode = xssMode;
    }

    public List<String> getResponseWrapExcludePaths() {
        return responseWrapExcludePaths;
    }

    public void setResponseWrapExcludePaths(List<String> responseWrapExcludePaths) {
        this.responseWrapExcludePaths = responseWrapExcludePaths == null ? new ArrayList<>() : responseWrapExcludePaths;
    }

    public List<String> getXssExcludePaths() {
        return xssExcludePaths;
    }

    public void setXssExcludePaths(List<String> xssExcludePaths) {
        this.xssExcludePaths = xssExcludePaths == null ? new ArrayList<>() : xssExcludePaths;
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

    public I18n getI18n() {
        return i18n;
    }

    public void setI18n(I18n i18n) {
        this.i18n = i18n == null ? new I18n() : i18n;
    }

    public int getMaxStringLength() {
        return maxStringLength;
    }

    public void setMaxStringLength(int maxStringLength) {
        this.maxStringLength = maxStringLength;
    }

    public OpenApi getOpenApi() {
        return openApi;
    }

    public void setOpenApi(OpenApi openApi) {
        this.openApi = openApi == null ? new OpenApi() : openApi;
    }

    /**
     * 错误文案国际化配置。
     */
    public static class I18n {

        /**
         * 是否启用错误文案国际化。
         *
         * <p>关闭后框架直接使用错误码默认消息和内置英文提示，不做任何 {@code MessageSource} 查找。</p>
         */
        private boolean enabled = true;

        /**
         * 固定使用的语言标签，例如 {@code zh-CN}、{@code en}。
         *
         * <p>留空时按请求语言解析（Spring MVC 默认读取 {@code Accept-Language}，客户端未声明时取服务端默认语言）。
         * 只对内部系统、或产品明确只提供单一语言时才需要固定。</p>
         */
        private String defaultLocale = "";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getDefaultLocale() {
            return defaultLocale;
        }

        public void setDefaultLocale(String defaultLocale) {
            this.defaultLocale = defaultLocale == null ? "" : defaultLocale.trim();
        }
    }

    /**
     * 代理转发与身份透传信任配置。
     *
     * <p>默认不信任任何代理：客户端 IP 取 {@code remoteAddr}，{@code X-User-Id}/{@code X-Tenant-Id} 被忽略。</p>
     */
    public static class Forwarding {

        /**
         * 可信代理 IP 或 CIDR 列表，例如网关、Ingress 所在网段 {@code 10.0.0.0/8}。
         *
         * <p>只有请求直连对端命中该列表时，才会解析 {@code X-Forwarded-For} 获取客户端 IP。
         * 显式配置 {@code 0.0.0.0/0} 表示信任所有来源，仅适用于网络层已隔离的内网服务。</p>
         */
        private List<String> trustedProxies = new ArrayList<>();

        /**
         * 是否信任可信代理透传的 {@code X-User-Id}/{@code X-Tenant-Id} 身份请求头。
         *
         * <p>默认 {@code false}。开启后仍要求直连对端命中 {@link #trustedProxies}，
         * 且上游网关必须先删除外部请求携带的同名请求头。</p>
         */
        private boolean trustIdentityHeaders = false;

        /**
         * 是否无条件信任入站 {@code X-Gray-Tag} 灰度请求头（即使直连对端未配置在 {@link #trustedProxies} 中）。
         *
         * <p>默认 {@code false}：默认仅当请求来自 {@link #trustedProxies} 中的可信代理时才采纳灰度头；
         * 内网直连调试或全链路灰度联调时可显式开启。</p>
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
     * 默认 OpenAPI 分组。
     */
    public static class OpenApi {

        /**
         * 分组名称；为空时不注册分组文档。
         */
        private String group;

        /**
         * 分组匹配的路径模式。
         */
        private List<String> paths = new ArrayList<>();

        public String getGroup() {
            return group;
        }

        public void setGroup(String group) {
            this.group = group;
        }

        public List<String> getPaths() {
            return paths;
        }

        public void setPaths(List<String> paths) {
            this.paths = paths == null ? new ArrayList<>() : paths;
        }
    }

    /**
     * Web 限流配置。
     */
    public static class RateLimit {

        /**
         * 是否启用限流拦截器。
         */
        private boolean enabled = true;

        /**
         * 限流生效模式（仅 Servlet 栈）：ANNOTATION_ONLY 只对标注 {@code @RateLimit} 的方法/类限流；GLOBAL 对所有未排除路径
         * 应用默认阈值。WebFlux 栈没有 {@code @RateLimit} 注解，始终按 GLOBAL 方式对未排除路径限流。
         */
        @NotNull(message = "chaos.web.rate-limit.mode must not be null")
        private RateLimitMode mode = RateLimitMode.ANNOTATION_ONLY;

        /**
         * 不参与 Web 限流拦截的路径模式（Ant 风格），例如健康检查、OpenAPI 与错误页。
         */
        private List<String> excludePaths = new ArrayList<>(List.of(
                "/actuator/**", "/v3/api-docs/**", "/swagger-ui/**", "/error"));

        /**
         * 默认每秒许可数，在 {@code @RateLimit} 未指定阈值或 {@code mode=GLOBAL} 时生效。
         */
        @Min(value = 1, message = "chaos.web.rate-limit.default-permits-per-second must be positive")
        private int defaultPermitsPerSecond = 100;

        /**
         * 默认内存限流器最多保留的 key 数。
         */
        @Min(value = 1, message = "chaos.web.rate-limit.max-local-keys must be positive")
        private int maxLocalKeys = 10_000;

        /**
         * 底层限流存储（如 Redis）异常时是否降级放行。默认拒绝（返回 429）：放行意味着打挂 Redis 就能关掉防刷。
         * 4.4.0 之前默认放行；只读接口可以用 @RateLimit(onError = ALLOW) 单独放行。
         */
        private boolean failOpen = false;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public RateLimitMode getMode() {
            return mode;
        }

        public void setMode(RateLimitMode mode) {
            this.mode = mode == null ? RateLimitMode.ANNOTATION_ONLY : mode;
        }

        public List<String> getExcludePaths() {
            return excludePaths;
        }

        public void setExcludePaths(List<String> excludePaths) {
            this.excludePaths = excludePaths == null ? new ArrayList<>() : excludePaths;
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
    }

    /**
     * Web 幂等配置。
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
         * 需要做幂等校验的 HTTP 方法列表，不在列表中的请求直接放行。
         */
        @NotNull(message = "chaos.web.idempotent.methods must not be null")
        private List<String> methods = new ArrayList<>(List.of("POST", "PUT", "PATCH", "DELETE"));

        /**
         * 幂等 key 保留时间。
         */
        @NotNull(message = "chaos.web.idempotent.ttl must not be null")
        private Duration ttl = Duration.ofMinutes(5);

        /**
         * 默认内存幂等仓储最多保留的 key 数。
         */
        @Min(value = 1, message = "chaos.web.idempotent.max-local-keys must be positive")
        private int maxLocalKeys = 10_000;

        /**
         * 是否校验请求载荷指纹（查询参数、表单参数与请求体的 SHA-256），默认关闭。开启后同一幂等键携带不同载荷
         * 再次提交返回 422（COMMON_IDEMPOTENT_PAYLOAD_MISMATCH），而不是作为新请求执行。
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
            this.headerName = (headerName == null || headerName.isBlank()) ? "Idempotency-Key" : headerName.trim();
        }

        public List<String> getMethods() {
            return methods;
        }

        public void setMethods(List<String> methods) {
            this.methods = methods == null ? new ArrayList<>() : methods;
        }

        /**
         * 判断 HTTP 方法是否需要幂等校验。
         *
         * @param method HTTP 方法名
         * @return 在 {@code methods} 中（忽略大小写）时返回 {@code true}
         */
        public boolean appliesTo(String method) {
            return method != null && methods.stream().anyMatch(candidate -> candidate != null
                    && candidate.trim().equalsIgnoreCase(method));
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

        public Replay getReplay() {
            return replay;
        }

        public void setReplay(Replay replay) {
            this.replay = replay == null ? new Replay() : replay;
        }
    }

    /**
     * 重复请求响应回放配置。
     */
    public static class Replay {

        /**
         * 是否回放首次响应。
         *
         * <p>默认关闭，保持"重复请求返回 409"的既有行为。开启后 {@code @Idempotent} 接口的重复请求
         * 会直接返回首次执行的状态码与响应体，并带上 {@code Idempotency-Replayed: true} 响应头。
         * 开启需要付出两项成本：写请求的响应体会被缓存一份用于采集，以及每个幂等请求多一次快照查询。</p>
         */
        private boolean enabled = false;

        /**
         * 单次响应体最大缓存大小，超过则不保存快照，该 key 的重复请求退回 409。
         */
        @NotNull(message = "chaos.web.idempotent.replay.max-body-size must not be null")
        private DataSize maxBodySize = DataSize.ofKilobytes(64);

        /**
         * 需要一并回放的响应头。
         *
         * <p>默认只有 {@code Location}：创建类接口的资源地址在响应头里，不回放就无法与首次响应等价。
         * 其余响应头由本次请求重新生成，回放旧值会产生误导。</p>
         */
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

    /**
     * Web 限流拦截模式。
     */
    public enum RateLimitMode {
        /**
         * 仅对标注 {@code @RateLimit} 的方法或类执行限流。
         */
        ANNOTATION_ONLY,
        /**
         * 对所有未在 exclude-paths 中的接口按默认阈值执行限流。
         */
        GLOBAL
    }
}
