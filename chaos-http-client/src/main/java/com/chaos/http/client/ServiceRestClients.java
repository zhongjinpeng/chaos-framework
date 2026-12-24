package com.chaos.http.client;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.core.JacksonException;
import com.chaos.core.exception.BizException;
import com.chaos.core.result.ApiResult;
import com.chaos.core.result.DefaultApiResult;
import com.chaos.http.client.feign.RemoteServiceErrorCode;
import com.chaos.trace.TraceHeaders;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpOutputMessage;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.AbstractGenericHttpMessageConverter;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.converter.HttpMessageNotWritableException;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

/**
 * Spring 6 声明式 {@code @HttpExchange} 客户端与受治理 {@link RestClient} 工厂。
 *
 * <p>自动挂载全链路 W3C Trace / 租户 / 用户 / 灰度头透传、可选服务间 OAuth2 Bearer 令牌注入、
 * 统一弹性治理拦截器，以及与 OpenFeign 一致的 {@link ApiResult} 信封自动拆包和 {@link ServiceErrorTranslator}
 * 错误码翻译能力，为不依赖 OpenFeign 的 Spring Boot 4 微服务提供零样板代码的声明式 RPC 调用能力。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ServiceRestClients {

    private static final Set<String> SUCCESS_CODES = Set.of("0", "200", "SUCCESS");

    private static final int MAX_RESPONSE_BYTES = 16 * 1024 * 1024;

    private static final int MAX_ERROR_BYTES = 64 * 1024;

    private static final ServiceErrorTranslator DEFAULT_ERROR_TRANSLATOR =
            (code, message) -> new BizException(new RemoteServiceErrorCode(code, message), message);

    private final ServiceHttpClients httpClients;

    private final ServiceTokenProvider tokenProvider;

    private final ObjectMapper objectMapper;

    private final ServiceErrorTranslator errorTranslator;

    private final boolean unwrapResult;

    private volatile IdentityHeaderTargets identityHeaderTargets = IdentityHeaderTargets.defaults();

    /**
     * 创建不带自动服务令牌注入的 {@link RestClient} 工厂。
     *
     * @param httpClients 底层受治理 HTTP 客户端池
     */
    public ServiceRestClients(ServiceHttpClients httpClients) {
        this(httpClients, null);
    }

    /**
     * 创建自动注入服务令牌与链路追踪头的 {@link RestClient} 工厂。
     *
     * @param httpClients 底层受治理 HTTP 客户端池
     * @param tokenProvider 可选服务令牌提供器
     */
    public ServiceRestClients(ServiceHttpClients httpClients, ServiceTokenProvider tokenProvider) {
        this(httpClients, tokenProvider, null, null, true);
    }

    /**
     * 创建具备自定义序列化器与业务错误码翻译器的 {@link RestClient} 工厂（默认开启 {@link ApiResult} 自动拆包）。
     *
     * @param httpClients 底层受治理 HTTP 客户端池
     * @param tokenProvider 可选服务令牌提供器
     * @param objectMapper JSON 序列化器，为空时使用注册了标准模块的默认实例
     * @param errorTranslator 下游错误码翻译器，为空时默认翻译为 {@link BizException}
     */
    public ServiceRestClients(
            ServiceHttpClients httpClients,
            ServiceTokenProvider tokenProvider,
            ObjectMapper objectMapper,
            ServiceErrorTranslator errorTranslator) {
        this(httpClients, tokenProvider, objectMapper, errorTranslator, true);
    }

    /**
     * 创建完整配置的 {@link RestClient} 工厂。
     *
     * @param httpClients 底层受治理 HTTP 客户端池
     * @param tokenProvider 可选服务令牌提供器
     * @param objectMapper JSON 序列化器，为空时使用注册了标准模块的默认实例
     * @param errorTranslator 下游错误码翻译器，为空时默认翻译为 {@link BizException}
     * @param unwrapResult 是否对非 {@link ApiResult} 目标类型自动拆包统一响应信封
     */
    public ServiceRestClients(
            ServiceHttpClients httpClients,
            ServiceTokenProvider tokenProvider,
            ObjectMapper objectMapper,
            ServiceErrorTranslator errorTranslator,
            boolean unwrapResult) {
        this.httpClients = Objects.requireNonNull(httpClients, "httpClients must not be null");
        this.tokenProvider = tokenProvider;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
        this.errorTranslator = errorTranslator != null ? errorTranslator : DEFAULT_ERROR_TRANSLATOR;
        this.unwrapResult = unwrapResult;
    }

    /**
     * 设置哪些目标可以收到身份请求头（{@code X-User-Id}、{@code X-Tenant-Id}）；链路请求头始终发送。
     *
     * <p>默认只发给服务发现形式的地址，见 {@link IdentityHeaderTargets}。</p>
     *
     * @param identityHeaderTargets 目标规则，为 {@code null} 时恢复默认
     * @return 当前工厂
     * @since 4.4.0
     */
    public ServiceRestClients setIdentityHeaderTargets(IdentityHeaderTargets identityHeaderTargets) {
        this.identityHeaderTargets =
                identityHeaderTargets == null ? IdentityHeaderTargets.defaults() : identityHeaderTargets;
        return this;
    }

    /**
     * 返回当前客户端工厂使用的业务错误码翻译器。
     *
     * @return 非空的 {@link ServiceErrorTranslator}
     */
    public ServiceErrorTranslator errorTranslator() {
        return errorTranslator;
    }

    /**
     * 统一拆包显式声明为 {@link ApiResult}（或 {@link DefaultApiResult}）的下游响应信封。
     *
     * <p>当响应为空或 {@link ApiResult#isSuccess()} 为 {@code false} 时，统一通过 {@link #errorTranslator()}
     * 翻译并抛出业务异常；成功时返回 {@link ApiResult#data()}。</p>
     *
     * @param result 下游返回的 {@link ApiResult} 信封
     * @param <T> 业务数据类型
     * @return 拆包后的业务数据（可能为 {@code null}）
     */
    public <T> T unwrap(ApiResult<T> result) {
        if (result == null) {
            throw errorTranslator.translate("REMOTE_EMPTY_RESPONSE", "服务调用未返回有效响应");
        }
        if (!result.isSuccess()) {
            String code = result.code() == null || result.code().isBlank() ? "REMOTE_SERVICE_ERROR" : result.code();
            String message = result.message() == null || result.message().isBlank() ? "服务调用失败" : result.message();
            throw errorTranslator.translate(code, message);
        }
        return result.data();
    }

    /**
     * 创建面向指定基础地址与超时配置的受治理 {@link RestClient}。
     *
     * @param baseUrl 目标服务基础 URL（校验协议合法性）
     * @param connectTimeoutMillis 连接超时毫秒数
     * @param readTimeoutMillis 读取超时毫秒数
     * @return 线程安全的 {@link RestClient}
     */
    public RestClient createRestClient(String baseUrl, int connectTimeoutMillis, int readTimeoutMillis) {
        URI validatedBase = ServiceHttpAddress.resolve(baseUrl, "/");
        // 令牌与 trace 拦截器排在熔断拦截器之前：申请 client_credentials 令牌（最长等锁 8 秒）不计入下游调用超时，
        // 授权服务变慢时不会让下游服务的熔断器误打开
        ClientHttpRequestInterceptor governance = (request, body, execution) -> {
            HttpHeaders headers = request.getHeaders();
            for (Map.Entry<String, String> entry : TraceHeaders.outgoingTrace().entrySet()) {
                if (!headers.containsHeader(entry.getKey())) {
                    headers.set(entry.getKey(), entry.getValue());
                }
            }
            if (identityHeaderTargets.isInternal(request.getURI())) {
                for (Map.Entry<String, String> entry : TraceHeaders.outgoingIdentity().entrySet()) {
                    if (!headers.containsHeader(entry.getKey())) {
                        headers.set(entry.getKey(), entry.getValue());
                    }
                }
            }
            String sentToken = null;
            if (tokenProvider != null && !headers.containsHeader(HttpHeaders.AUTHORIZATION)) {
                String token = tokenProvider.token();
                if (token != null && !token.isBlank()) {
                    headers.setBearerAuth(token);
                    sentToken = token;
                }
            }
            var response = execution.execute(request, body);
            if (sentToken != null && response.getStatusCode().value() == 401) {
                // 只使本次携带的旧令牌失效，下一次调用重新申请；并发 401 不会清掉其他线程刚刷新的令牌
                tokenProvider.invalidate(sentToken);
            }
            return response;
        };
        // 与 forTimeouts 共用连接池、弹性拦截器与 Boot 配置的消息转换器；错误处理由下方的错误码翻译接管
        RestClient.Builder builder = httpClients.builderForTimeouts(connectTimeoutMillis, readTimeoutMillis)
                .requestInterceptors(interceptors -> interceptors.add(0, governance))
                .baseUrl(validatedBase)
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {
                    byte[] bodyBytes = readErrorBody(response.getBody());
                    if (bodyBytes.length > 0) {
                        try {
                            JsonNode tree = objectMapper.readTree(bodyBytes);
                            if (tree != null && tree.isObject() && tree.hasNonNull("code")) {
                                String code = tree.path("code").asString("");
                                if (!code.isBlank()) {
                                    String message = tree.path("message").asString("服务调用失败");
                                    throw errorTranslator.translate(code, message);
                                }
                            }
                        } catch (JacksonException ignored) {
                            // 非 JSON 错误体交由下方标准 RestClientResponseException 保留原始 HTTP 状态
                        }
                    }
                    HttpHeaders responseHeaders = response.getHeaders();
                    Charset charset = responseHeaders.getContentType() != null
                            && responseHeaders.getContentType().getCharset() != null
                            ? responseHeaders.getContentType().getCharset()
                            : StandardCharsets.UTF_8;
                    throw new RestClientResponseException(
                            "HTTP " + response.getStatusCode().value() + " " + response.getStatusText(),
                            response.getStatusCode(),
                            response.getStatusText(),
                            responseHeaders,
                            bodyBytes,
                            charset);
                });
        if (unwrapResult) {
            ApiResultUnwrappingMessageConverter unwrapping =
                    new ApiResultUnwrappingMessageConverter(objectMapper, errorTranslator);
            builder.configureMessageConverters(converters -> converters.configureMessageConvertersList(
                    list -> list.add(0, unwrapping)));
        }
        return builder.build();
    }

    /**
     * 为标注了 {@code @HttpExchange} 的接口创建动态代理客户端。
     *
     * @param serviceType 声明式 HTTP 服务接口类型
     * @param baseUrl 目标服务基础 URL
     * @param connectTimeoutMillis 连接超时毫秒数
     * @param readTimeoutMillis 读取超时毫秒数
     * @param <S> 接口类型参数
     * @return 声明式客户端代理实例
     */
    public <S> S createProxy(
            Class<S> serviceType,
            String baseUrl,
            int connectTimeoutMillis,
            int readTimeoutMillis) {
        Objects.requireNonNull(serviceType, "serviceType must not be null");
        RestClient restClient = createRestClient(baseUrl, connectTimeoutMillis, readTimeoutMillis);
        HttpServiceProxyFactory factory = HttpServiceProxyFactory.builderFor(RestClientAdapter.create(restClient))
                .build();
        return factory.createClient(serviceType);
    }

    private static byte[] readErrorBody(InputStream body) throws IOException {
        if (body == null) {
            return new byte[0];
        }
        try (InputStream in = body) {
            return in.readNBytes(MAX_ERROR_BYTES);
        }
    }

    /**
     * 仅针对读取方向生效的 JSON 响应拆包转换器。
     */
    private static final class ApiResultUnwrappingMessageConverter extends AbstractGenericHttpMessageConverter<Object> {

        private final ObjectMapper objectMapper;

        private final ServiceErrorTranslator errorTranslator;

        private ApiResultUnwrappingMessageConverter(
                ObjectMapper objectMapper,
                ServiceErrorTranslator errorTranslator) {
            super(MediaType.APPLICATION_JSON, new MediaType("application", "*+json"));
            this.objectMapper = objectMapper;
            this.errorTranslator = errorTranslator;
        }

        @Override
        public boolean canRead(Type type, Class<?> contextClass, MediaType mediaType) {
            if (!canRead(mediaType)) {
                return false;
            }
            if (isInterfaceApiResult(type)) {
                return true;
            }
            return !isBypassType(type);
        }

        @Override
        public boolean canWrite(Type type, Class<?> clazz, MediaType mediaType) {
            return false;
        }

        @Override
        protected boolean supports(Class<?> clazz) {
            return !isBypassClass(clazz);
        }

        @Override
        protected Object readInternal(Class<?> clazz, HttpInputMessage inputMessage)
                throws IOException, HttpMessageNotReadableException {
            return read(clazz, null, inputMessage);
        }

        @Override
        public Object read(Type type, Class<?> contextClass, HttpInputMessage inputMessage)
                throws IOException, HttpMessageNotReadableException {
            byte[] bytes = readBounded(inputMessage.getBody());
            if (bytes.length == 0) {
                return null;
            }
            if (isInterfaceApiResult(type)) {
                return decodeInterfaceApiResult(bytes, type);
            }
            JsonNode tree = objectMapper.readTree(bytes);
            if (isResultEnvelope(tree)) {
                String code = tree.path("code").asString();
                if (!SUCCESS_CODES.contains(code)) {
                    throw errorTranslator.translate(code, tree.path("message").asString("服务调用失败"));
                }
                JsonNode data = tree.get("data");
                if (data == null || data.isNull()) {
                    return null;
                }
                return objectMapper.convertValue(data, objectMapper.constructType(type));
            }
            return objectMapper.readValue(bytes, objectMapper.constructType(type));
        }

        @Override
        protected void writeInternal(Object o, Type type, HttpOutputMessage outputMessage)
                throws HttpMessageNotWritableException {
            throw new UnsupportedOperationException("ApiResultUnwrappingMessageConverter is read-only");
        }

        private Object decodeInterfaceApiResult(byte[] bytes, Type type) throws IOException {
            JavaType targetType;
            if (type instanceof ParameterizedType pt) {
                Type[] args = pt.getActualTypeArguments();
                JavaType dataType = args.length == 1
                        ? objectMapper.constructType(args[0])
                        : objectMapper.constructType(Object.class);
                targetType = objectMapper.getTypeFactory().constructParametricType(DefaultApiResult.class, dataType);
            } else {
                targetType = objectMapper.constructType(DefaultApiResult.class);
            }
            // 与 3.x（Jackson 2）一致：下游信封缺少 timestamp 时按 0 读取，不因 Jackson 3 的基本类型空值检查失败
            return objectMapper.readerFor(targetType)
                    .without(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                    .readValue(bytes);
        }

        private static byte[] readBounded(InputStream body) throws IOException {
            if (body == null) {
                return new byte[0];
            }
            byte[] chunk = body.readNBytes(MAX_RESPONSE_BYTES + 1);
            if (chunk.length > MAX_RESPONSE_BYTES) {
                throw new IOException("RestClient response body exceeds maximum allowed size of " + MAX_RESPONSE_BYTES + " bytes");
            }
            return chunk;
        }

        private static boolean isResultEnvelope(JsonNode tree) {
            return ResultEnvelopes.isResultEnvelope(tree);
        }

        private static boolean isInterfaceApiResult(Type type) {
            if (type instanceof ParameterizedType pt && pt.getRawType() instanceof Class<?> raw) {
                return raw == ApiResult.class || raw == DefaultApiResult.class;
            }
            // DefaultApiResult 也走框架解析：Spring 默认的 Jackson 3 转换器会因信封缺少基本类型 timestamp 而失败
            return type == ApiResult.class || type == DefaultApiResult.class;
        }

        private static boolean isBypassType(Type type) {
            if (type instanceof ParameterizedType pt && pt.getRawType() instanceof Class<?> raw) {
                return isBypassClass(raw);
            }
            if (type instanceof Class<?> cls) {
                return isBypassClass(cls);
            }
            return false;
        }

        private static boolean isBypassClass(Class<?> cls) {
            return cls == void.class
                    || cls == Void.class
                    || cls == byte[].class
                    || cls == String.class
                    || Resource.class.isAssignableFrom(cls)
                    || ResponseEntity.class.isAssignableFrom(cls)
                    || ApiResult.class.isAssignableFrom(cls);
        }

        @Override
        public List<MediaType> getSupportedMediaTypes(Class<?> clazz) {
            return getSupportedMediaTypes();
        }
    }
}
