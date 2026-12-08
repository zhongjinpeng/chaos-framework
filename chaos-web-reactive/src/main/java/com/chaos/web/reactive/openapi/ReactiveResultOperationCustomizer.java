package com.chaos.web.reactive.openapi;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.result.ApiResult;
import com.chaos.web.reactive.annotation.IgnoreReactiveWrap;
import com.chaos.web.reactive.idempotent.Idempotent;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.Parameter;
import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.Locale;
import org.reactivestreams.Publisher;
import org.springdoc.core.customizers.GlobalOperationCustomizer;
import org.springframework.core.ResolvableType;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpEntity;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.method.HandlerMethod;
import reactor.core.publisher.Flux;

/**
 * WebFlux 响应式栈 OpenAPI 操作定制器：
 * <ol>
 *     <li>为标注 {@code @Idempotent} 的接口自动注入 {@code Idempotency-Key}（或自定义头名）请求头参数；</li>
 *     <li>当开启 {@code chaos.web.reactive.response-wrap-enabled=true} 且控制器/方法未标注 {@link IgnoreReactiveWrap} 时，
 *     解包 {@code Mono<T>}、{@code Flux<T>} 与 {@code Mono<ResponseEntity<T>>}，将 2xx JSON 响应文档统一包装为
 *     {@code ApiResult<T>} / {@code ApiResult<List<T>>}。</li>
 * </ol>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ReactiveResultOperationCustomizer implements GlobalOperationCustomizer {

    private static final String HEADER_LOCATION = "header";
    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 128;
    private static final String REQUEST_KEY_PATTERN = "^[!-~]{1," + MAX_IDEMPOTENCY_KEY_LENGTH + "}$";

    private final boolean responseWrapEnabled;
    private final String idempotencyHeaderName;

    /**
     * 创建定制器（默认开启响应包装、使用标准 {@code Idempotency-Key} 请求头）。
     */
    public ReactiveResultOperationCustomizer() {
        this(true, ChaosHeaders.IDEMPOTENCY_KEY);
    }

    /**
     * 创建定制器。
     *
     * @param responseWrapEnabled 是否开启统一 {@code ApiResult} 响应包装
     * @param idempotencyHeaderName 幂等请求头名称
     */
    public ReactiveResultOperationCustomizer(boolean responseWrapEnabled, String idempotencyHeaderName) {
        this.responseWrapEnabled = responseWrapEnabled;
        this.idempotencyHeaderName = (idempotencyHeaderName == null || idempotencyHeaderName.isBlank())
                ? ChaosHeaders.IDEMPOTENCY_KEY
                : idempotencyHeaderName.trim();
    }

    @Override
    public Operation customize(Operation operation, HandlerMethod handler) {
        if (operation == null || handler == null) {
            return operation;
        }
        customizeIdempotencyHeader(operation, handler);
        if (!responseWrapEnabled || isIgnored(handler) || isStreamingMapping(handler) || operation.getResponses() == null) {
            return operation;
        }
        UnwrappedReturn unwrapped = unwrapReturnType(handler);
        Class<?> body = unwrapped.bodyType();
        if (body == byte[].class
                || ApiResult.class.isAssignableFrom(body)
                || Resource.class.isAssignableFrom(body)
                || ServerSentEvent.class.isAssignableFrom(body)) {
            return operation;
        }
        operation.getResponses().forEach((status, response) -> {
            if (!status.startsWith("2") || response == null || response.getContent() == null) {
                return;
            }
            response.getContent().forEach((media, content) -> {
                String mime = media.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
                if (!("application/json".equals(mime) || mime.endsWith("+json") || "*/*".equals(mime))) {
                    return;
                }
                Schema<?> data = content.getSchema();
                if (data == null
                        || data instanceof ApiResultSchema
                        || "#/components/schemas/ApiResult".equals(data.get$ref())
                        || "#/components/schemas/DefaultApiResult".equals(data.get$ref())
                        || "binary".equals(data.getFormat())) {
                    return;
                }
                Schema<?> payload = data;
                if (unwrapped.flux() && !(data instanceof ArraySchema) && !"array".equals(data.getType())) {
                    payload = new ArraySchema().items(data);
                }
                content.setSchema(new ApiResultSchema(payload));
            });
        });
        return operation;
    }

    private void customizeIdempotencyHeader(Operation operation, HandlerMethod handler) {
        IdempotencySpec spec = resolveIdempotencySpec(handler.getMethod());
        if (spec == null || !spec.key().isBlank() || hasDocumentedHeader(operation, idempotencyHeaderName)) {
            return;
        }
        operation.addParametersItem(new Parameter()
                .name(idempotencyHeaderName)
                .in(HEADER_LOCATION)
                .required(spec.requireKey())
                .description("同一业务操作的首次请求与重试必须使用相同值；新的业务操作请更换。"
                        + "允许 1-128 个非空格可打印 ASCII 字符。")
                .schema(new StringSchema()
                        .minLength(1)
                        .maxLength(MAX_IDEMPOTENCY_KEY_LENGTH)
                        .pattern(REQUEST_KEY_PATTERN)));
    }

    private static IdempotencySpec resolveIdempotencySpec(Method method) {
        if (method == null) {
            return null;
        }
        Idempotent direct = method.getAnnotation(Idempotent.class);
        if (direct != null) {
            return new IdempotencySpec(direct.key(), direct.requireKey());
        }
        for (Annotation annotation : method.getAnnotations()) {
            Class<? extends Annotation> type = annotation.annotationType();
            if ("Idempotent".equals(type.getSimpleName())) {
                String key = invokeStringAttribute(annotation, type, "key", "");
                boolean requireKey = invokeBooleanAttribute(annotation, type, "requireKey", true);
                return new IdempotencySpec(key, requireKey);
            }
        }
        return null;
    }

    private static String invokeStringAttribute(
            Annotation instance, Class<? extends Annotation> type, String name, String fallback) {
        try {
            Object value = type.getMethod(name).invoke(instance);
            return value instanceof String str ? str : fallback;
        } catch (ReflectiveOperationException ex) {
            return fallback;
        }
    }

    private static boolean invokeBooleanAttribute(
            Annotation instance, Class<? extends Annotation> type, String name, boolean fallback) {
        try {
            Object value = type.getMethod(name).invoke(instance);
            return value instanceof Boolean bool ? bool : fallback;
        } catch (ReflectiveOperationException ex) {
            return fallback;
        }
    }

    private static boolean hasDocumentedHeader(Operation operation, String headerName) {
        return operation.getParameters() != null && operation.getParameters().stream()
                .anyMatch(parameter -> HEADER_LOCATION.equals(parameter.getIn())
                        && headerName.equalsIgnoreCase(parameter.getName()));
    }

    private static boolean isIgnored(HandlerMethod handler) {
        return handler.hasMethodAnnotation(IgnoreReactiveWrap.class)
                || handler.getBeanType().isAnnotationPresent(IgnoreReactiveWrap.class);
    }

    private static boolean isStreamingMapping(HandlerMethod handler) {
        RequestMapping mapping = AnnotatedElementUtils.findMergedAnnotation(handler.getMethod(), RequestMapping.class);
        if (mapping == null) {
            return false;
        }
        for (String produced : mapping.produces()) {
            if (produced.contains(MediaType.TEXT_EVENT_STREAM_VALUE)
                    || produced.contains(MediaType.APPLICATION_NDJSON_VALUE)) {
                return true;
            }
        }
        return false;
    }

    private static UnwrappedReturn unwrapReturnType(HandlerMethod handler) {
        ResolvableType type = ResolvableType.forMethodParameter(handler.getReturnType());
        boolean flux = false;
        Class<?> raw = type.resolve(Object.class);
        if (Publisher.class.isAssignableFrom(raw)) {
            flux = Flux.class.isAssignableFrom(raw);
            type = type.getGeneric(0);
            raw = type.resolve(Object.class);
        }
        if (HttpEntity.class.isAssignableFrom(raw)) {
            type = type.as(HttpEntity.class).getGeneric(0);
            raw = type.resolve(Object.class);
            if (Publisher.class.isAssignableFrom(raw)) {
                flux = flux || Flux.class.isAssignableFrom(raw);
                type = type.getGeneric(0);
                raw = type.resolve(Object.class);
            }
        }
        return new UnwrappedReturn(raw, flux);
    }

    private record IdempotencySpec(String key, boolean requireKey) {
    }

    private record UnwrappedReturn(Class<?> bodyType, boolean flux) {
    }

    private static final class ApiResultSchema extends ObjectSchema {

        private ApiResultSchema(Schema<?> data) {
            addProperty("code", new StringSchema().description("业务码，0 表示成功").example("0"));
            addProperty("message", new StringSchema().description("提示信息").example("success"));
            addProperty("data", data);
            addProperty("traceId", new StringSchema().description("链路追踪标识"));
            addProperty("timestamp", new IntegerSchema().format("int64").description("服务器时间戳，单位毫秒"));
        }
    }
}
