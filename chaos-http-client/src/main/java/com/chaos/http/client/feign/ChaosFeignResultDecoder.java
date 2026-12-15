package com.chaos.http.client.feign;

import tools.jackson.databind.DeserializationFeature;
import com.chaos.core.result.ApiResult;
import com.chaos.core.result.DefaultApiResult;
import com.chaos.http.client.ServiceErrorTranslator;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import feign.Response;
import feign.codec.Decoder;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Objects;
import java.util.Set;

/**
 * OpenFeign {@link Decoder} 适配器：自动解包服务端 {@code Result} / {@link ApiResult} 信封。
 *
 * <p>行为约定：</p>
 * <ul>
 *     <li>接口声明直接返回业务类型（如 {@code OrderDto}）时，若响应体为 {@code {"code":"0","data":...}}，
 *     自动解包 {@code data} 字段；若 {@code code} 非成功码则通过 {@link ServiceErrorTranslator} 抛出异常。</li>
 *     <li>接口声明显式返回 {@code Result<T>} / {@link ApiResult}、{@code ResponseEntity<T>} 或 {@code byte[]} 时，
 *     保持原样透传反序列化，兼容既有契约写法。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ChaosFeignResultDecoder implements Decoder {

    private static final Set<String> SUCCESS_CODES = Set.of("0", "200", "SUCCESS");

    /**
     * 单次 Feign JSON 响应解码允许缓存的最大字节数（默认 16 MiB），防止上游返回异常超大流耗尽堆内存。
     */
    static final int MAX_RESPONSE_BYTES = 16 * 1024 * 1024;

    private final Decoder delegate;

    private final ObjectMapper objectMapper;

    private final ServiceErrorTranslator errorTranslator;

    public ChaosFeignResultDecoder(
            Decoder delegate,
            ObjectMapper objectMapper,
            ServiceErrorTranslator errorTranslator) {
        this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.errorTranslator = Objects.requireNonNull(errorTranslator, "errorTranslator must not be null");
    }

    @Override
    public Object decode(Response response, Type type) throws IOException {
        if (type == void.class || type == Void.class || response.status() == 204 || response.body() == null) {
            return delegate.decode(response, type);
        }
        if (isExplicitEnvelopeOrRawType(type)) {
            if (isInterfaceApiResult(type)) {
                return decodeAsDefaultApiResult(response, type);
            }
            return delegate.decode(response, type);
        }
        byte[] bytes;
        try (InputStream in = response.body().asInputStream()) {
            bytes = readBounded(in, MAX_RESPONSE_BYTES);
        }
        if (bytes.length == 0) {
            return null;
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

    static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
        byte[] chunk = in.readNBytes(maxBytes + 1);
        if (chunk.length > maxBytes) {
            throw new IOException("Feign response body exceeds maximum allowed size of " + maxBytes + " bytes");
        }
        return chunk;
    }

    private static boolean isResultEnvelope(JsonNode tree) {
        if (tree == null || !tree.isObject() || !tree.hasNonNull("code")) {
            return false;
        }
        return tree.has("data") || (tree.has("message") && tree.has("traceId"));
    }

    private Object decodeAsDefaultApiResult(Response response, Type type) throws IOException {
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
        try (InputStream in = response.body().asInputStream()) {
            byte[] bytes = readBounded(in, MAX_RESPONSE_BYTES);
            if (bytes.length == 0) {
                return null;
            }
            // 与 3.x（Jackson 2）一致：下游信封缺少 timestamp 时按 0 读取，不因 Jackson 3 的基本类型空值检查失败
            return objectMapper.readerFor(targetType)
                    .without(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                    .readValue(bytes);
        }
    }

    private static boolean isInterfaceApiResult(Type type) {
        if (type instanceof ParameterizedType pt && pt.getRawType() instanceof Class<?> raw) {
            return raw == ApiResult.class || raw == DefaultApiResult.class;
        }
        // DefaultApiResult 也走框架解析：Spring 默认的 Jackson 3 转换器会因信封缺少基本类型 timestamp 而失败
        return type == ApiResult.class || type == DefaultApiResult.class;
    }

    private static boolean isExplicitEnvelopeOrRawType(Type type) {
        if (type instanceof ParameterizedType pt && pt.getRawType() instanceof Class<?> raw) {
            return ApiResult.class.isAssignableFrom(raw)
                    || "org.springframework.http.ResponseEntity".equals(raw.getName());
        }
        if (type instanceof Class<?> cls) {
            return ApiResult.class.isAssignableFrom(cls)
                    || byte[].class.equals(cls)
                    || String.class.equals(cls)
                    || "org.springframework.http.ResponseEntity".equals(cls.getName());
        }
        return false;
    }
}
