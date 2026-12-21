package com.chaos.http.client;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.RequestContext;
import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;
import tools.jackson.databind.ObjectMapper;

/**
 * 面向服务间 {@code @HttpExchange} 契约的受治理声明式代理工厂。
 *
 * <p>在 {@link ServiceRestClients} 之上统一封装：根地址与路径前缀安全校验（{@link ServiceHttpAddress}）、
 * 调用方服务身份校验与可选调用方头注入、委托租户与操作人请求头注入、写请求自动补齐幂等键以及
 * {@link BoundedClientHttpResponseInterceptor} 有界响应读取，消除各消费服务重复编写客户端支撑类的样板代码。</p>
 *
 * @author Michael
 * @since 4.3.0
 */
public final class ServiceExchangeClientFactory {

    private final ServiceHttpClients httpClients;

    private final ObjectMapper objectMapper;

    private final String baseUrl;

    private final String caller;

    private final String callerHeader;

    private final ServiceTokenProvider tokenProvider;

    private final int connectTimeoutMillis;

    private final int readTimeoutMillis;

    private final int maxResponseBytes;

    private final String tenantHeader;

    private final Supplier<String> tenantSupplier;

    private final boolean requireTenant;

    private final String operatorHeader;

    private final Supplier<String> operatorSupplier;

    private final boolean operatorFallbackToCaller;

    private final boolean autoIdempotencyKey;

    private final ServiceErrorTranslator defaultErrorTranslator;

    private ServiceExchangeClientFactory(Builder builder) {
        this.httpClients = Objects.requireNonNull(builder.httpClients, "httpClients must not be null");
        this.objectMapper = builder.objectMapper != null ? builder.objectMapper : new ObjectMapper();
        String pathPrefix = builder.expectedPathPrefix == null || builder.expectedPathPrefix.isBlank()
                ? "/"
                : builder.expectedPathPrefix;
        ServiceHttpAddress.resolve(builder.baseUrl, pathPrefix);
        if (builder.expectedCaller != null && !builder.expectedCaller.isBlank()
                && !builder.expectedCaller.equals(builder.caller)) {
            throw new IllegalArgumentException("服务调用身份不合法，期望: " + builder.expectedCaller);
        }
        if (builder.connectTimeoutMillis <= 0 || builder.readTimeoutMillis <= 0) {
            throw new IllegalArgumentException("HTTP 超时必须为正数");
        }
        if (builder.maxResponseBytes < 0) {
            throw new IllegalArgumentException("响应上限不能为负数");
        }
        this.baseUrl = builder.baseUrl;
        this.caller = builder.caller == null ? "" : builder.caller.trim();
        this.callerHeader = builder.callerHeader == null ? "" : builder.callerHeader.trim();
        this.tokenProvider = builder.tokenProvider;
        this.connectTimeoutMillis = builder.connectTimeoutMillis;
        this.readTimeoutMillis = builder.readTimeoutMillis;
        this.maxResponseBytes = builder.maxResponseBytes;
        this.tenantHeader = builder.tenantHeader == null ? "" : builder.tenantHeader.trim();
        this.tenantSupplier = builder.tenantSupplier;
        this.requireTenant = builder.requireTenant;
        this.operatorHeader = builder.operatorHeader == null ? "" : builder.operatorHeader.trim();
        this.operatorSupplier = builder.operatorSupplier;
        this.operatorFallbackToCaller = builder.operatorFallbackToCaller;
        this.autoIdempotencyKey = builder.autoIdempotencyKey;
        this.defaultErrorTranslator = builder.defaultErrorTranslator;
    }

    /**
     * 按配置创建服务令牌提供方：已配置服务密钥时使用 {@link ClientCredentialsTokenProvider}；
     * 未配置密钥且允许回退时透传当前请求 Bearer 令牌（{@link RequestBearerTokenProvider}），否则启动期快速失败。
     *
     * @param properties 强类型服务客户端配置
     * @param scope 服务间 OAuth2 scope
     * @param httpClients 受治理的 HTTP 客户端池
     * @param allowBearerFallback 未配置密钥时是否回退透传当前请求令牌
     * @return 服务令牌提供方
     */
    public static ServiceTokenProvider tokenProvider(
            ServiceClientProperties properties,
            String scope,
            ServiceHttpClients httpClients,
            boolean allowBearerFallback) {
        Objects.requireNonNull(properties, "properties must not be null");
        Objects.requireNonNull(httpClients, "httpClients must not be null");
        if (properties.hasClientSecret() || !allowBearerFallback) {
            return new ClientCredentialsTokenProvider(
                    properties.getAuthBase(),
                    properties.getClientId(),
                    properties.getClientSecret(),
                    scope,
                    httpClients);
        }
        return new RequestBearerTokenProvider();
    }

    /**
     * 创建工厂构建器。
     *
     * @param httpClients 受治理的 HTTP 客户端池
     * @param objectMapper JSON 序列化器，可为 {@code null}
     * @return 构建器实例
     */
    public static Builder builder(ServiceHttpClients httpClients, ObjectMapper objectMapper) {
        return new Builder(httpClients, objectMapper);
    }

    /**
     * 使用默认错误码翻译器为 {@code @HttpExchange} 契约接口创建声明式代理。
     *
     * @param apiType 声明式 HTTP 契约接口
     * @param <T> 契约接口类型
     * @return 线程安全的声明式代理
     */
    public <T> T createProxy(Class<T> apiType) {
        return createProxy(apiType, defaultErrorTranslator);
    }

    /**
     * 使用指定错误码翻译器为 {@code @HttpExchange} 契约接口创建声明式代理。
     *
     * @param apiType 声明式 HTTP 契约接口
     * @param errorTranslator 下游错误码翻译器；为 {@code null} 时使用默认翻译器
     * @param <T> 契约接口类型
     * @return 线程安全的声明式代理
     */
    public <T> T createProxy(Class<T> apiType, ServiceErrorTranslator errorTranslator) {
        Objects.requireNonNull(apiType, "apiType must not be null");
        RestClient client = restClient(errorTranslator);
        return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(client))
                .build()
                .createClient(apiType);
    }

    /**
     * 构造附带委托请求头、可选幂等键与有界响应保护的受治理 {@link RestClient}。
     *
     * @param errorTranslator 下游错误码翻译器；为 {@code null} 时使用默认翻译器
     * @return 线程安全的 {@link RestClient}
     */
    public RestClient restClient(ServiceErrorTranslator errorTranslator) {
        ServiceErrorTranslator effectiveTranslator =
                errorTranslator != null ? errorTranslator : defaultErrorTranslator;
        ServiceRestClients restClients = new ServiceRestClients(
                httpClients, tokenProvider, objectMapper, effectiveTranslator);
        RestClient.Builder clientBuilder = restClients
                .createRestClient(baseUrl, connectTimeoutMillis, readTimeoutMillis)
                .mutate();
        if (needsDelegationInterceptor()) {
            clientBuilder.requestInterceptor(delegationInterceptor());
        }
        if (maxResponseBytes > 0) {
            clientBuilder.requestInterceptor(new BoundedClientHttpResponseInterceptor(maxResponseBytes));
        }
        return clientBuilder.build();
    }

    private boolean needsDelegationInterceptor() {
        return (!callerHeader.isEmpty() && !caller.isEmpty())
                || !tenantHeader.isEmpty()
                || !operatorHeader.isEmpty()
                || autoIdempotencyKey;
    }

    private ClientHttpRequestInterceptor delegationInterceptor() {
        return (request, body, execution) -> {
            HttpHeaders headers = request.getHeaders();
            if (!callerHeader.isEmpty() && !caller.isEmpty()) {
                headers.set(callerHeader, caller);
            }
            if (!tenantHeader.isEmpty() && !headers.containsHeader(tenantHeader)) {
                String tenant = tenantSupplier == null ? RequestContext.tenantId() : tenantSupplier.get();
                if (tenant != null && !tenant.isBlank()) {
                    headers.set(tenantHeader, tenant);
                } else if (requireTenant) {
                    throw new BizException(CommonErrorCode.FORBIDDEN);
                }
            }
            if (!operatorHeader.isEmpty() && !headers.containsHeader(operatorHeader)) {
                String operator = operatorSupplier == null ? RequestContext.userId() : operatorSupplier.get();
                if (operator != null && !operator.isBlank()) {
                    headers.set(operatorHeader, operator);
                } else if (operatorFallbackToCaller && !caller.isEmpty()) {
                    headers.set(operatorHeader, caller);
                }
            }
            if (autoIdempotencyKey
                    && HttpMethod.POST.equals(request.getMethod())
                    && !headers.containsHeader(ChaosHeaders.IDEMPOTENCY_KEY)) {
                headers.set(ChaosHeaders.IDEMPOTENCY_KEY, UUID.randomUUID().toString());
            }
            return execution.execute(request, body);
        };
    }

    /**
     * {@link ServiceExchangeClientFactory} 流式构建器。
     */
    public static final class Builder {

        private final ServiceHttpClients httpClients;

        private final ObjectMapper objectMapper;

        private String baseUrl;

        private String expectedPathPrefix = "/";

        private String caller;

        private String expectedCaller;

        private String callerHeader;

        private ServiceTokenProvider tokenProvider;

        private int connectTimeoutMillis = ServiceHttpDefaults.CONNECT_TIMEOUT_MILLIS;

        private int readTimeoutMillis = ServiceHttpDefaults.READ_TIMEOUT_MILLIS;

        private int maxResponseBytes;

        private String tenantHeader;

        private Supplier<String> tenantSupplier;

        private boolean requireTenant;

        private String operatorHeader;

        private Supplier<String> operatorSupplier;

        private boolean operatorFallbackToCaller;

        private boolean autoIdempotencyKey;

        private ServiceErrorTranslator defaultErrorTranslator;

        private Builder(ServiceHttpClients httpClients, ObjectMapper objectMapper) {
            this.httpClients = Objects.requireNonNull(httpClients, "httpClients must not be null");
            this.objectMapper = objectMapper;
        }

        /**
         * 从 {@link ServiceClientProperties} 一次性导入基础地址、调用方、超时与响应体上限。
         *
         * @param properties 强类型服务客户端配置
         * @return 当前构建器
         */
        public Builder properties(ServiceClientProperties properties) {
            Objects.requireNonNull(properties, "properties must not be null");
            this.baseUrl = properties.getBaseUrl();
            this.caller = properties.getCaller();
            this.connectTimeoutMillis = properties.getConnectTimeoutMillis();
            this.readTimeoutMillis = properties.getReadTimeoutMillis();
            this.maxResponseBytes = properties.getMaxResponseBytes();
            return this;
        }

        /**
         * 设置目标服务基础 URL。
         */
        public Builder baseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
            return this;
        }

        /**
         * 设置用于安全校验的预期内部路径前缀（例如 {@code /internal/foundation}）。
         */
        public Builder expectedPathPrefix(String expectedPathPrefix) {
            this.expectedPathPrefix = expectedPathPrefix;
            return this;
        }

        /**
         * 设置调用方服务身份标识。
         */
        public Builder caller(String caller) {
            this.caller = caller;
            return this;
        }

        /**
         * 校验调用方服务身份必须等于预期值。
         */
        public Builder expectedCaller(String expectedCaller) {
            this.expectedCaller = expectedCaller;
            return this;
        }

        /**
         * 设置可选的调用方身份请求头名称（例如 {@code X-Foundation-Caller}）。
         */
        public Builder callerHeader(String callerHeader) {
            this.callerHeader = callerHeader;
            return this;
        }

        /**
         * 设置服务令牌提供方。
         */
        public Builder tokenProvider(ServiceTokenProvider tokenProvider) {
            this.tokenProvider = tokenProvider;
            return this;
        }

        /**
         * 设置连接超时毫秒数。
         */
        public Builder connectTimeoutMillis(int connectTimeoutMillis) {
            this.connectTimeoutMillis = connectTimeoutMillis;
            return this;
        }

        /**
         * 设置读取超时毫秒数。
         */
        public Builder readTimeoutMillis(int readTimeoutMillis) {
            this.readTimeoutMillis = readTimeoutMillis;
            return this;
        }

        /**
         * 设置最大响应体字节数；为 {@code 0} 表示不额外挂载响应体字节上限拦截器。
         */
        public Builder maxResponseBytes(int maxResponseBytes) {
            this.maxResponseBytes = maxResponseBytes;
            return this;
        }

        /**
         * 配置默认从 {@link RequestContext} 提取的委托租户与操作人请求头。
         */
        public Builder delegatedHeaders(String tenantHeader, String operatorHeader) {
            return delegatedHeaders(tenantHeader, RequestContext::tenantId, operatorHeader, RequestContext::userId);
        }

        /**
         * 配置自定义委托租户与操作人请求头及取值来源。
         */
        public Builder delegatedHeaders(
                String tenantHeader,
                Supplier<String> tenantSupplier,
                String operatorHeader,
                Supplier<String> operatorSupplier) {
            this.tenantHeader = tenantHeader;
            this.tenantSupplier = tenantSupplier;
            this.operatorHeader = operatorHeader;
            this.operatorSupplier = operatorSupplier;
            return this;
        }

        /**
         * 设置委托租户缺失时是否拒绝请求（抛出 {@code FORBIDDEN}）。
         */
        public Builder requireTenant(boolean requireTenant) {
            this.requireTenant = requireTenant;
            return this;
        }

        /**
         * 设置当前操作人为空时是否回退使用 {@code caller} 作为操作人头取值。
         */
        public Builder operatorFallbackToCaller(boolean operatorFallbackToCaller) {
            this.operatorFallbackToCaller = operatorFallbackToCaller;
            return this;
        }

        /**
         * 设置 POST 请求未显式携带 {@code Idempotency-Key} 时是否自动生成随机 UUID。
         */
        public Builder autoIdempotencyKey(boolean autoIdempotencyKey) {
            this.autoIdempotencyKey = autoIdempotencyKey;
            return this;
        }

        /**
         * 设置工厂默认的下游错误码翻译器。
         */
        public Builder errorTranslator(ServiceErrorTranslator defaultErrorTranslator) {
            this.defaultErrorTranslator = defaultErrorTranslator;
            return this;
        }

        /**
         * 校验配置并构建不可变的 {@link ServiceExchangeClientFactory}。
         *
         * @return 声明式代理工厂实例
         */
        public ServiceExchangeClientFactory build() {
            return new ServiceExchangeClientFactory(this);
        }
    }
}
