package com.chaos.web.reactive.client;

import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.exception.ErrorCode;
import com.chaos.core.result.ApiResult;
import com.chaos.core.result.DefaultApiResult;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.ResolvableType;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

/**
 * 响应式 {@code WebClient} 下游统一 {@link ApiResult} 信封解包辅助工具。
 *
 * <p>对齐 OpenFeign 侧 {@code ChaosFeignResultDecoder} 的解包语义：当下游返回成功状态（{@code code} 为
 * {@code "0"}、{@code "200"} 或 {@code "SUCCESS"}）时自动提取 {@code data} 字段；当返回非成功码或 HTTP 4xx/5xx
 * 错误信封时自动翻译为 {@link BizException}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ReactiveApiResults {

    private static final Set<String> SUCCESS_CODES = Set.of("0", "200", "SUCCESS");

    private static final BiFunction<String, String, RuntimeException> DEFAULT_TRANSLATOR =
            (code, message) -> new BizException(new RemoteApiErrorCode(code, message), message);

    private ReactiveApiResults() {
    }

    /**
     * 解包已反序列化的 {@link ApiResult} Mono，非成功业务码转换为 {@link BizException}。
     *
     * @param envelopeMono 包含 {@link ApiResult} 的响应式流
     * @param <T> 业务数据类型
     * @return 解包后的业务数据 Mono（{@code data == null} 时返回空 Mono）
     */
    public static <T> Mono<T> unwrap(Mono<? extends ApiResult<T>> envelopeMono) {
        return unwrap(envelopeMono, DEFAULT_TRANSLATOR);
    }

    /**
     * 使用自定义错误翻译器解包 {@link ApiResult} Mono。
     *
     * @param envelopeMono 包含 {@link ApiResult} 的响应式流
     * @param errorTranslator 非成功错误码与文案到异常的翻译函数
     * @param <T> 业务数据类型
     * @return 解包后的业务数据 Mono
     */
    public static <T> Mono<T> unwrap(
            Mono<? extends ApiResult<T>> envelopeMono,
            BiFunction<String, String, ? extends RuntimeException> errorTranslator) {
        Objects.requireNonNull(envelopeMono, "envelopeMono must not be null");
        BiFunction<String, String, ? extends RuntimeException> translator =
                errorTranslator == null ? DEFAULT_TRANSLATOR : errorTranslator;
        return envelopeMono.flatMap(envelope -> {
            String code = envelope.code();
            if (code != null && SUCCESS_CODES.contains(code)) {
                return Mono.justOrEmpty(envelope.data());
            }
            String resolvedCode = (code == null || code.isBlank())
                    ? CommonErrorCode.INTERNAL_ERROR.code()
                    : code;
            String resolvedMessage = (envelope.message() == null || envelope.message().isBlank())
                    ? "Remote service invocation failed"
                    : envelope.message();
            return Mono.error(translator.apply(resolvedCode, resolvedMessage));
        });
    }

    /**
     * 执行 {@code WebClient} 请求并将下游返回的 {@link DefaultApiResult} 信封自动解包为指定类型。
     *
     * @param requestSpec 已构造好的 {@code WebClient.RequestHeadersSpec}
     * @param dataType 目标业务类型
     * @param <T> 业务数据类型
     * @return 解包后的业务对象 Mono
     */
    public static <T> Mono<T> retrieve(WebClient.RequestHeadersSpec<?> requestSpec, Class<T> dataType) {
        Objects.requireNonNull(requestSpec, "requestSpec must not be null");
        Objects.requireNonNull(dataType, "dataType must not be null");
        ParameterizedTypeReference<WireEnvelope<T>> envelopeType = envelopeType(ResolvableType.forClass(dataType));
        return requestSpec.exchangeToMono(response -> decodeEnvelopeResponse(response, envelopeType));
    }

    /**
     * 执行 {@code WebClient} 请求并将下游返回的泛型 {@link DefaultApiResult} 信封（如 {@code List<OrderDto>}）解包。
     *
     * @param requestSpec 已构造好的 {@code WebClient.RequestHeadersSpec}
     * @param dataType 目标泛型引用
     * @param <T> 业务数据类型
     * @return 解包后的业务对象 Mono
     */
    public static <T> Mono<T> retrieve(
            WebClient.RequestHeadersSpec<?> requestSpec,
            ParameterizedTypeReference<T> dataType) {
        Objects.requireNonNull(requestSpec, "requestSpec must not be null");
        Objects.requireNonNull(dataType, "dataType must not be null");
        ParameterizedTypeReference<WireEnvelope<T>> envelopeType =
                envelopeType(ResolvableType.forType(dataType.getType()));
        return requestSpec.exchangeToMono(response -> decodeEnvelopeResponse(response, envelopeType));
    }

    @SuppressWarnings("unchecked")
    private static <T> ParameterizedTypeReference<WireEnvelope<T>> envelopeType(ResolvableType innerType) {
        ResolvableType resolved = ResolvableType.forClassWithGenerics(WireEnvelope.class, innerType);
        return (ParameterizedTypeReference<WireEnvelope<T>>)
                (ParameterizedTypeReference<?>) ParameterizedTypeReference.forType(resolved.getType());
    }

    private static <T> Mono<T> decodeEnvelopeResponse(
            ClientResponse response,
            ParameterizedTypeReference<WireEnvelope<T>> envelopeType) {
        if (response.statusCode().isError()) {
            return response.bodyToMono(WireEnvelope.class)
                    .flatMap(errorBody -> {
                        String code = errorBody.code() == null || errorBody.code().isBlank()
                                ? "HTTP_" + response.statusCode().value()
                                : errorBody.code();
                        String msg = errorBody.message() == null || errorBody.message().isBlank()
                                ? "HTTP " + response.statusCode().value()
                                : errorBody.message();
                        return Mono.<T>error(DEFAULT_TRANSLATOR.apply(code, msg));
                    })
                    .switchIfEmpty(Mono.defer(() -> Mono.error(DEFAULT_TRANSLATOR.apply(
                            "HTTP_" + response.statusCode().value(),
                            "Remote service failed with status " + response.statusCode().value()))));
        }
        return unwrap(response.bodyToMono(envelopeType).map(WireEnvelope::toResult));
    }

    /**
     * 线上信封的宽松读取形态：{@code timestamp} 用包装类型，下游缺少该字段时按 0 处理，与 3.x（Jackson 2）一致。
     * WebClient 使用应用注册的编解码器，无法在这里单独关闭 Jackson 3 的基本类型空值检查。
     */
    private record WireEnvelope<T>(String code, String message, T data, String traceId, Long timestamp) {

        DefaultApiResult<T> toResult() {
            return new DefaultApiResult<>(code, message, data, traceId, timestamp == null ? 0L : timestamp);
        }
    }

    private record RemoteApiErrorCode(String code, String message) implements ErrorCode {
    }
}
