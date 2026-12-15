package com.chaos.http.client.feign;

import com.chaos.http.client.ServiceErrorTranslator;
import com.chaos.http.client.ServiceTokenProvider;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import feign.Response;
import feign.codec.DefaultErrorDecoder;
import feign.codec.ErrorDecoder;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;

/**
 * OpenFeign {@link ErrorDecoder}：从下游统一错误响应 {@code {"code":..., "message":...}} 还原业务异常。
 *
 * <p>无法解析出语义错误码时回退到 Feign 默认异常解码器，保留原始 HTTP 状态与响应信息。</p>
 *
 * <p>配置了 {@link ServiceTokenProvider} 时，下游返回 401 会以请求实际携带的 Bearer 令牌调用
 * {@link ServiceTokenProvider#invalidate(String)}，下一次调用重新申请服务令牌；本次调用仍按错误返回，
 * 不自动重试（Spring Cloud OpenFeign 默认 {@code Retryer} 不重试，返回 {@code RetryableException}
 * 只会改变调用方看到的异常类型）。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ChaosFeignErrorDecoder implements ErrorDecoder {

    private final ObjectMapper objectMapper;

    private final ServiceErrorTranslator errorTranslator;

    private static final String AUTHORIZATION_HEADER = "Authorization";

    private static final String BEARER_PREFIX = "Bearer ";

    private final ErrorDecoder fallback;

    private final ServiceTokenProvider tokenProvider;

    public ChaosFeignErrorDecoder(ObjectMapper objectMapper, ServiceErrorTranslator errorTranslator) {
        this(objectMapper, errorTranslator, new DefaultErrorDecoder());
    }

    public ChaosFeignErrorDecoder(
            ObjectMapper objectMapper,
            ServiceErrorTranslator errorTranslator,
            ErrorDecoder fallback) {
        this(objectMapper, errorTranslator, fallback, null);
    }

    /**
     * 创建在下游 401 时使缓存服务令牌失效的错误解码器。
     *
     * @param objectMapper JSON 序列化器
     * @param errorTranslator 下游错误码翻译器
     * @param fallback 无法解析语义错误码时的回退解码器
     * @param tokenProvider 服务令牌提供方，可为 {@code null}（不处理令牌失效）
     */
    public ChaosFeignErrorDecoder(
            ObjectMapper objectMapper,
            ServiceErrorTranslator errorTranslator,
            ErrorDecoder fallback,
            ServiceTokenProvider tokenProvider) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.errorTranslator = Objects.requireNonNull(errorTranslator, "errorTranslator must not be null");
        this.fallback = Objects.requireNonNull(fallback, "fallback must not be null");
        this.tokenProvider = tokenProvider;
    }

    @Override
    public Exception decode(String methodKey, Response response) {
        if (response.status() == 401 && tokenProvider != null) {
            String sent = sentBearerToken(response);
            if (sent != null) {
                tokenProvider.invalidate(sent);
            }
        }
        byte[] buffered = null;
        if (response.body() != null) {
            try (InputStream in = response.body().asInputStream()) {
                buffered = in.readNBytes(64 * 1024);
                if (buffered.length > 0) {
                    JsonNode tree = objectMapper.readTree(buffered);
                    if (tree != null && tree.isObject() && tree.hasNonNull("code")) {
                        String code = tree.path("code").asString("");
                        if (!code.isBlank()) {
                            String message = tree.path("message").asString("服务调用失败");
                            return errorTranslator.translate(code, message);
                        }
                    }
                }
            } catch (IOException ignored) {
                // 非 JSON 响应体回退给默认解码器。
            }
        }
        Response replayable = buffered != null ? response.toBuilder().body(buffered).build() : response;
        return fallback.decode(methodKey, replayable);
    }

    private static String sentBearerToken(Response response) {
        if (response.request() == null || response.request().headers() == null) {
            return null;
        }
        for (Map.Entry<String, Collection<String>> header : response.request().headers().entrySet()) {
            if (!AUTHORIZATION_HEADER.equalsIgnoreCase(header.getKey()) || header.getValue() == null) {
                continue;
            }
            for (String value : header.getValue()) {
                if (value != null && value.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
                    String token = value.substring(BEARER_PREFIX.length()).trim();
                    return token.isEmpty() ? null : token;
                }
            }
        }
        return null;
    }
}
