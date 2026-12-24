package com.chaos.web.reactive.exception;

import java.util.function.Function;
import com.chaos.core.exception.BizException;
import com.chaos.core.exception.ChaosException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.exception.ErrorCode;
import com.chaos.core.exception.ErrorCodeConventions;
import com.chaos.core.exception.SafeExceptionDiagnostics;
import com.chaos.core.result.ApiResult;
import com.chaos.core.result.DefaultApiResult;
import com.chaos.web.reactive.filter.ReactiveErrorResponseWriter;
import com.chaos.web.reactive.filter.ReactiveRequestContext;
import jakarta.validation.ConstraintViolationException;
import java.time.Instant;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.support.WebExchangeBindException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;

/**
 * WebFlux 响应式全局异常处理器。
 *
 * <p>将框架统一异常、参数绑定校验异常、数据冲突与未知异常转换为统一 {@link ApiResult} 结构，
 * 与 Servlet 侧 {@code GlobalExceptionHandler} 保持一致的错误码、状态码、国际化与敏感信息防泄漏约束。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@RestControllerAdvice
public class ReactiveGlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ReactiveGlobalExceptionHandler.class);

    private static final Set<String> SECURITY_EXCEPTION_TYPES = Set.of(
            "org.springframework.security.access.AccessDeniedException",
            "org.springframework.security.core.AuthenticationException");

    private static final Set<String> DATA_CONFLICT_TYPES = Set.of(
            "org.springframework.dao.DuplicateKeyException",
            "org.springframework.dao.PessimisticLockingFailureException",
            "org.springframework.dao.OptimisticLockingFailureException");

    private final Supplier<MessageSource> messageSourceSupplier;

    private volatile Function<String, HttpStatus> statusResolver;

    /**
     * 创建全局异常处理器，仅使用框架内置国际化资源包。
     */
    public ReactiveGlobalExceptionHandler() {
        this((Supplier<MessageSource>) () -> null);
    }

    /**
     * 创建全局异常处理器并接入应用 {@link MessageSource}。
     *
     * @param messageSource 应用消息源，可为 {@code null}
     */
    public ReactiveGlobalExceptionHandler(MessageSource messageSource) {
        this(() -> messageSource);
    }

    /**
     * 创建全局异常处理器并惰性获取应用 {@link MessageSource}。
     *
     * @param messageSourceSupplier 应用消息源提供者，可为 {@code null}
     */
    public ReactiveGlobalExceptionHandler(Supplier<MessageSource> messageSourceSupplier) {
        this.messageSourceSupplier = messageSourceSupplier == null ? () -> null : messageSourceSupplier;
    }

    /**
     * 处理框架统一异常。
     */
    @ExceptionHandler(ChaosException.class)
    public Mono<ResponseEntity<ApiResult<Void>>> handleChaosException(
            ChaosException ex, ServerWebExchange exchange) {
        HttpStatus status = resolveStatus(ex);
        MessageSource messageSource = messageSource();
        if (status.is5xxServerError()) {
            log.error("Reactive server error: code={} diagnostic={}",
                    ex.errorCode().code(), SafeExceptionDiagnostics.describe(ex));
            return Mono.just(ResponseEntity.status(status).body(
                    failure(ex.errorCode(),
                            ReactiveErrorResponseWriter.localize(ex.errorCode(), exchange, messageSource),
                            exchange)));
        }
        String message = ReactiveErrorResponseWriter.localize(
                ex.errorCode(), ex.getMessage(), exchange, messageSource);
        return Mono.just(ResponseEntity.status(status).body(failure(ex.errorCode(), message, exchange)));
    }

    /**
     * 处理 WebFlux 绑定与 JSR-303 字段校验异常，对齐 Servlet 侧输出 {@code <field> <message>}。
     */
    @ExceptionHandler(WebExchangeBindException.class)
    public Mono<ResponseEntity<ApiResult<Void>>> handleBindException(
            WebExchangeBindException ex, ServerWebExchange exchange) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .map(ReactiveGlobalExceptionHandler::formatFieldError)
                .filter(msg -> !msg.isBlank())
                .collect(Collectors.joining("; "));
        String message = detail.isEmpty()
                ? ReactiveErrorResponseWriter.localize(CommonErrorCode.BAD_REQUEST, exchange, messageSource())
                : detail;
        return Mono.just(ResponseEntity.badRequest().body(failure(CommonErrorCode.BAD_REQUEST, message, exchange)));
    }

    /**
     * 处理方法参数级约束违例。
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public Mono<ResponseEntity<ApiResult<Void>>> handleConstraintViolation(
            ConstraintViolationException ex, ServerWebExchange exchange) {
        String detail = ex.getConstraintViolations().stream()
                .map(v -> {
                    // 只返回叶子节点名：完整路径形如 createOrder.arg0.amount，会暴露方法名与参数位置
                    String path = leafName(v);
                    String text = v.getMessage();
                    if (text == null || text.isBlank()) {
                        return "";
                    }
                    return path == null || path.isBlank() ? text : path + " " + text;
                })
                .filter(msg -> !msg.isBlank())
                .collect(Collectors.joining("; "));
        String message = detail.isEmpty()
                ? ReactiveErrorResponseWriter.localize(CommonErrorCode.BAD_REQUEST, exchange, messageSource())
                : detail;
        return Mono.just(ResponseEntity.badRequest().body(failure(CommonErrorCode.BAD_REQUEST, message, exchange)));
    }

    /**
     * 处理请求体或查询参数解析失败。
     */
    @ExceptionHandler(ServerWebInputException.class)
    public Mono<ResponseEntity<ApiResult<Void>>> handleInputException(
            ServerWebInputException ex, ServerWebExchange exchange) {
        String message = ReactiveErrorResponseWriter.localize(CommonErrorCode.BAD_REQUEST, exchange, messageSource());
        return Mono.just(ResponseEntity.badRequest().body(failure(CommonErrorCode.BAD_REQUEST, message, exchange)));
    }

    /**
     * 处理其余异常：放行 Spring Security 异常、识别数据冲突并返回 409、保留 ErrorResponse 状态码、其余返回 500。
     */
    @ExceptionHandler(Exception.class)
    public Mono<ResponseEntity<ApiResult<Void>>> handleException(Exception ex, ServerWebExchange exchange)
            throws Exception {
        if (isInstanceOfAny(ex, SECURITY_EXCEPTION_TYPES)) {
            throw ex;
        }
        MessageSource messageSource = messageSource();
        if (isInstanceOfAny(ex, DATA_CONFLICT_TYPES)) {
            return Mono.just(ResponseEntity.status(HttpStatus.CONFLICT).body(
                    failure(CommonErrorCode.CONFLICT,
                            ReactiveErrorResponseWriter.localize(CommonErrorCode.CONFLICT, exchange, messageSource),
                            exchange)));
        }
        if (ex instanceof ErrorResponse errorResponse) {
            HttpStatus resolved = HttpStatus.resolve(errorResponse.getStatusCode().value());
            HttpStatus status = resolved == null ? HttpStatus.INTERNAL_SERVER_ERROR : resolved;
            // 与 Servlet 栈共用同一映射：404 / 405 / 415 等返回对应的 COMMON_* 错误码，而不是一律 BAD_REQUEST
            ErrorCode code = ErrorCodeConventions.forHttpStatus(status.value(), status.name(), status.getReasonPhrase());
            // 保留框架异常自带的协议响应头（Allow、Accept 等）
            return Mono.just(ResponseEntity.status(status).headers(errorResponse.getHeaders()).body(
                    failure(code, ReactiveErrorResponseWriter.localize(code, exchange, messageSource), exchange)));
        }
        // 与 Servlet 栈相同：只记录安全堆栈（类型与堆栈帧），不把异常对象交给日志框架，避免消息原文中的 SQL 与参数落盘
        log.error("Unhandled reactive exception: diagnostic={}", SafeExceptionDiagnostics.describe(ex));
        return Mono.just(ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(
                failure(CommonErrorCode.INTERNAL_ERROR,
                        ReactiveErrorResponseWriter.localize(CommonErrorCode.INTERNAL_ERROR, exchange, messageSource),
                        exchange)));
    }

    private MessageSource messageSource() {
        return messageSourceSupplier.get();
    }

    private static String formatFieldError(FieldError fieldError) {
        String field = fieldError.getField();
        String text = fieldError.getDefaultMessage();
        if (text == null || text.isBlank()) {
            return field == null ? "" : field;
        }
        return (field == null || field.isBlank()) ? text : field + " " + text;
    }

    private static ApiResult<Void> failure(ErrorCode code, String message, ServerWebExchange exchange) {
        return new DefaultApiResult<>(
                code.code(),
                message,
                null,
                ReactiveRequestContext.traceId(exchange),
                Instant.now().toEpochMilli());
    }

    /**
     * 设置业务错误码到 HTTP 状态码的映射器（{@code chaos.web.error-status.*}）。
     *
     * @param statusResolver 映射器，返回 {@code null} 表示交给框架默认约定；可为 {@code null}
     * @since 4.4.0
     */
    public void setStatusResolver(Function<String, HttpStatus> statusResolver) {
        this.statusResolver = statusResolver;
    }

    private HttpStatus resolveStatus(ChaosException ex) {
        ErrorCode errorCode = ex.errorCode();
        Function<String, HttpStatus> resolver = statusResolver;
        if (resolver != null && errorCode != null) {
            HttpStatus mapped = resolver.apply(errorCode.code());
            if (mapped != null) {
                return mapped;
            }
        }
        // 与 Servlet 栈共用同一约定，保证同一错误码在两种技术栈返回相同 HTTP 状态
        HttpStatus status = HttpStatus.resolve(ErrorCodeConventions.httpStatus(
                errorCode == null ? null : errorCode.code(), ex instanceof BizException));
        return status == null ? HttpStatus.INTERNAL_SERVER_ERROR : status;
    }

    private static boolean isInstanceOfAny(Throwable ex, Set<String> classNames) {
        Class<?> current = ex.getClass();
        while (current != null && current != Object.class) {
            if (classNames.contains(current.getName())) {
                return true;
            }
            current = current.getSuperclass();
        }
        return false;
    }

    /**
     * 返回约束违规路径的最后一个节点名。
     */
    static String leafName(jakarta.validation.ConstraintViolation<?> violation) {
        jakarta.validation.Path path = violation.getPropertyPath();
        String leaf = "";
        if (path != null) {
            for (jakarta.validation.Path.Node node : path) {
                // 容器元素节点名形如 <list element>、<map value>，取其所属的属性名
                if (node.getName() != null && !node.getName().isBlank() && !node.getName().startsWith("<")) {
                    leaf = node.getName();
                }
            }
        }
        return leaf;
    }
}
