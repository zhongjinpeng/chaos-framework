package com.chaos.web.exception;

import com.chaos.core.exception.BizException;
import com.chaos.core.exception.ChaosException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.exception.ErrorCode;
import com.chaos.core.exception.ErrorCodeConventions;
import com.chaos.core.exception.SafeExceptionDiagnostics;
import com.chaos.web.i18n.ChaosMessageKeys;
import com.chaos.web.i18n.ErrorMessageResolver;
import com.chaos.web.i18n.MessageSourceErrorMessageResolver;
import com.chaos.web.result.Result;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Path;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.ErrorResponse;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 全局异常处理器。
 *
 * <p>负责将框架异常、参数校验异常和未知异常统一转换为 {@link Result}，保持 Web 层响应结构一致。</p>
 *
 * <p>设计要点：</p>
 * <ul>
 *     <li>Spring 自带的 {@link ErrorResponse} 异常（{@code ResponseStatusException}、{@code NoResourceFoundException}、
 *     {@code MaxUploadSizeExceededException} 等）沿用异常自身的 HTTP 状态码，不再一律变成 500，
 *     避免扫描器请求刷出大量 error 日志。</li>
 *     <li>Spring Security 的 {@code AccessDeniedException} / {@code AuthenticationException} 原样抛出，
 *     交给 {@code ExceptionTranslationFilter} 按认证状态返回 401 或 403，而不是被兜底成 500。</li>
 *     <li>5xx 的 {@link ChaosException} 记录 error 日志并保留堆栈，但响应只返回错误码默认消息，
 *     避免把数据库、下游服务等内部信息泄露给调用方。</li>
 *     <li>参数校验失败只记录请求定位信息和字段路径，不记录字段值和堆栈，避免日志噪音和敏感信息泄露。</li>
 *     <li>所有对外文案统一经过 {@link ErrorMessageResolver} 解析。此前错误码默认消息是英文、而这里的参数校验
 *     提示是硬编码中文，同一个服务的错误响应会中英混杂，且客户端语言完全无法影响文案；
 *     统一解析后 {@code Accept-Language} 对框架内置提示同样生效。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /**
     * 需要交还给 Spring Security 过滤器处理的异常类型（按类名匹配，避免强依赖 spring-security）。
     */
    private static final Set<String> SECURITY_EXCEPTION_TYPES = Set.of(
            "org.springframework.security.access.AccessDeniedException",
            "org.springframework.security.core.AuthenticationException"
    );

    /** 只识别明确的写入冲突；按继承链类名分类，避免 Web 服务强制依赖 spring-tx。 */
    private static final Set<String> DATA_CONFLICT_TYPES = Set.of(
            "org.springframework.dao.DuplicateKeyException",
            "org.springframework.dao.PessimisticLockingFailureException",
            "org.springframework.dao.OptimisticLockingFailureException"
    );

    /**
     * 多条字段校验提示之间的分隔符。
     */
    private static final String VALIDATION_SEPARATOR = "; ";

    private final ErrorCodeHttpStatusMapper statusMapper;

    private final ErrorMessageResolver messageResolver;

    /**
     * 创建全局异常处理器，使用框架内置文案资源包。
     */
    public GlobalExceptionHandler() {
        this(null, null);
    }

    /**
     * 创建全局异常处理器并指定错误码到 HTTP 状态码的映射。
     */
    public GlobalExceptionHandler(ErrorCodeHttpStatusMapper statusMapper) {
        this(statusMapper, null);
    }

    /**
     * 创建全局异常处理器。
     *
     * @param statusMapper 错误码到 HTTP 状态码的映射，可为 {@code null}
     * @param messageResolver 文案解析器；为 {@code null} 时只使用框架内置资源包，
     *        这样脱离 Spring 容器直接 new 出来的处理器（例如 MockMvc 单元测试）文案行为与运行时一致
     */
    public GlobalExceptionHandler(ErrorCodeHttpStatusMapper statusMapper, ErrorMessageResolver messageResolver) {
        this.statusMapper = statusMapper;
        this.messageResolver = messageResolver != null
                ? messageResolver
                : new MessageSourceErrorMessageResolver(() -> null, null);
    }

    /**
     * 处理框架统一异常。
     */
    @ExceptionHandler(ChaosException.class)
    public ResponseEntity<Result<Void>> handleChaosException(ChaosException ex) {
        HttpStatus status = resolveStatus(ex);
        if (status.is5xxServerError()) {
            log.error("Server error: code={} diagnostic={}", ex.errorCode().code(), SafeExceptionDiagnostics.describe(ex));
            return ResponseEntity.status(status).body(failure(ex.errorCode()));
        }
        if (ex.getCause() == null) {
            log.debug("Business rejected: code={}, message={}", ex.errorCode().code(), ex.getMessage());
        } else {
            // 业务拒绝不记 ERROR；带根因时附上安全堆栈，开启 DEBUG 即可定位如“无法解析工作簿”背后的原始异常
            log.debug("Business rejected: code={}, message={}, cause={}",
                    ex.errorCode().code(), ex.getMessage(), SafeExceptionDiagnostics.describe(ex.getCause()));
        }
        return ResponseEntity.status(status)
                .body(Result.failure(ex.errorCode(), messageResolver.resolve(ex.errorCode(), ex.getMessage())));
    }

    /**
     * 处理 {@code @RequestBody} 参数校验异常。
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Result<Void>> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpServletRequest request) {
        logValidation(request, ex.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getField)
                .distinct()
                .toList());
        return ResponseEntity.badRequest().body(badRequest(fieldErrorMessage(ex.getBindingResult().getFieldErrors())));
    }

    /**
     * 处理表单和查询参数绑定异常。
     */
    @ExceptionHandler(BindException.class)
    public ResponseEntity<Result<Void>> handleBindException(BindException ex, HttpServletRequest request) {
        logValidation(request, ex.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getField)
                .distinct()
                .toList());
        return ResponseEntity.badRequest().body(badRequest(fieldErrorMessage(ex.getBindingResult().getFieldErrors())));
    }

    /**
     * 处理方法参数约束校验异常。
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<Result<Void>> handleConstraintViolation(
            ConstraintViolationException ex, HttpServletRequest request) {
        logValidation(request, ex.getConstraintViolations().stream()
                .map(violation -> String.valueOf(violation.getPropertyPath()))
                .distinct()
                .toList());
        // 对外只返回叶子节点名：完整路径形如 createOrder.arg0.amount，会暴露方法名与参数位置
        String message = ex.getConstraintViolations().stream()
                .map(violation -> validationField(leafName(violation), violation.getMessage()))
                .collect(Collectors.joining(VALIDATION_SEPARATOR));
        return ResponseEntity.badRequest().body(badRequest(message));
    }

    /**
     * 处理 @RequestParam 缺失:必填查询参数未提供。
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Result<Void>> handleMissingParam(MissingServletRequestParameterException ex) {
        String message = messageResolver.resolve(ChaosMessageKeys.MISSING_PARAMETER,
                "Missing required parameter: " + ex.getParameterName(), ex.getParameterName());
        return ResponseEntity.badRequest().body(badRequest(message));
    }

    /**
     * 处理 @RequestHeader 缺失。
     */
    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<Result<Void>> handleMissingHeader(MissingRequestHeaderException ex) {
        String message = messageResolver.resolve(ChaosMessageKeys.MISSING_HEADER,
                "Missing required request header: " + ex.getHeaderName(), ex.getHeaderName());
        return ResponseEntity.badRequest().body(badRequest(message));
    }

    /**
     * 处理参数类型转换失败(如把字符串当 Integer)。
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Result<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        String expected = ex.getRequiredType() != null ? ex.getRequiredType().getSimpleName() : "<unknown>";
        String message = messageResolver.resolve(ChaosMessageKeys.TYPE_MISMATCH,
                "Parameter " + ex.getName() + " has an invalid type, expected " + expected, ex.getName(), expected);
        return ResponseEntity.badRequest().body(badRequest(message));
    }

    /**
     * 处理请求体解析失败(JSON 格式错误、字段类型错误等)。
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Result<Void>> handleMessageNotReadable(HttpMessageNotReadableException ex) {
        log.warn("Request body parse failed, exceptionType={}", ex.getMostSpecificCause().getClass().getName());
        return ResponseEntity
                .badRequest()
                .body(badRequest(messageResolver.resolve(ChaosMessageKeys.MALFORMED_BODY, "Malformed request body")));
    }

    /**
     * 处理不支持的 HTTP 方法。错误码与 405 状态码保持一致。
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<Result<Void>> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        String message = messageResolver.resolve(ChaosMessageKeys.METHOD_NOT_SUPPORTED,
                "Request method not supported: " + ex.getMethod(), ex.getMethod());
        // 带上 Allow 响应头（RFC 9110 要求 405 必须携带）
        return ResponseEntity
                .status(HttpStatus.METHOD_NOT_ALLOWED)
                .headers(ex.getHeaders())
                .body(Result.failure(CommonErrorCode.METHOD_NOT_ALLOWED, message));
    }

    /**
     * 处理不支持的 Content-Type。错误码与 415 状态码保持一致。
     */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<Result<Void>> handleMediaTypeNotSupported(HttpMediaTypeNotSupportedException ex) {
        String contentType = ex.getContentType() != null ? ex.getContentType().toString() : "<unknown>";
        String message = messageResolver.resolve(ChaosMessageKeys.MEDIA_TYPE_NOT_SUPPORTED,
                "Content-Type not supported: " + contentType, contentType);
        // 带上 Accept / Accept-Patch 响应头，告诉客户端可用的媒体类型
        return ResponseEntity
                .status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .headers(ex.getHeaders())
                .body(Result.failure(CommonErrorCode.UNSUPPORTED_MEDIA_TYPE, message));
    }

    /**
     * 处理静态资源或路由不存在。
     *
     * <p>扫描器会大量请求不存在的路径，只记录 debug 日志。</p>
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Result<Void>> handleNoResourceFound(NoResourceFoundException ex) {
        log.debug("No resource found: {}", ex.getResourcePath());
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(failure(CommonErrorCode.NOT_FOUND));
    }

    /** 未分类的参数异常可能来自内部数据损坏，不能当作客户端校验失败或回显原文。 */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Result<Void>> handleIllegalArgument(IllegalArgumentException ex) {
        // describe 包含整条 cause 链的类型与堆栈帧，不含消息原文（可能带入参与数据）
        log.error("Unclassified argument failure: {}", SafeExceptionDiagnostics.describe(ex));
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(failure(CommonErrorCode.INTERNAL_ERROR));
    }

    /**
     * 处理未被业务显式捕获的异常（无响应对象时按"响应未提交"判断客户端断开）。
     *
     * @param ex 异常
     * @return 统一错误响应；客户端已断开时为 {@code null}
     * @throws Exception Spring Security 异常原样抛出
     */
    public ResponseEntity<Result<Void>> handleException(Exception ex) throws Exception {
        return handleException(ex, null);
    }

    /**
     * 处理未被业务显式捕获的异常。
     *
     * <p>客户端断开（返回 {@code null}、不写响应体）只认明确的断开类型；消息为 Broken pipe / Connection reset
     * 的 IO 异常只在它本身就是顶层异常且响应已开始写出时才算客户端断开——数据库、Redis、下游 HTTP 的
     * 同类错误被包装后不会被误判，仍按 500 返回并记 ERROR。</p>
     *
     * @throws Exception Spring Security 异常原样抛出，交由安全过滤器链处理
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> handleException(Exception ex, HttpServletResponse response) throws Exception {
        if (isSecurityException(ex)) {
            throw ex;
        }
        if (isClientAbort(ex, response != null && response.isCommitted())) {
            // 客户端已断开：不是服务端故障，也无法再写出响应，返回 null 表示已处理且不写响应体
            log.debug("Client aborted the connection: type={}", ex.getClass().getName());
            return null;
        }
        if (ex instanceof ErrorResponse errorResponse) {
            return handleErrorResponse(ex, errorResponse);
        }
        if (matchesExceptionType(ex, DATA_CONFLICT_TYPES)) {
            // 不打印异常消息或 cause：其中可能包含 SQL、用户名、邮箱和绑定参数。
            log.debug("Database write conflict: type={}", ex.getClass().getName());
            return ResponseEntity.status(HttpStatus.CONFLICT).body(failure(CommonErrorCode.CONFLICT));
        }
        log.error("Unhandled exception: {}", SafeExceptionDiagnostics.describe(ex));
        return ResponseEntity
                .status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(failure(CommonErrorCode.INTERNAL_ERROR));
    }

    /**
     * 按 Spring {@link ErrorResponse} 自带的状态码返回，4xx 不打 error 日志且不回显异常原文。
     */
    private ResponseEntity<Result<Void>> handleErrorResponse(Exception ex, ErrorResponse errorResponse) {
        HttpStatusCode statusCode = errorResponse.getStatusCode();
        ErrorCode errorCode = errorCodeFor(statusCode);
        if (statusCode.is5xxServerError()) {
            log.error("Framework server error: status={} diagnostic={}", statusCode.value(), SafeExceptionDiagnostics.describe(ex));
        } else {
            log.debug("Framework client error: status={}, exception={}", statusCode.value(), ex.toString());
        }
        // 保留框架异常自带的协议响应头（Allow、Accept、Retry-After 等）
        return ResponseEntity.status(statusCode).headers(errorResponse.getHeaders()).body(failure(errorCode));
    }

    /**
     * 判断异常是否由客户端断开连接引起。
     *
     * <ul>
     *     <li>cause 链中出现 Spring {@link AsyncRequestNotUsableException}、Tomcat {@code ClientAbortException}
     *     或 Jetty {@code EofException}：这些类型只在写出 Servlet 响应时抛出；</li>
     *     <li>消息为 Broken pipe / Connection reset by peer 的 {@link IOException}：只检查顶层异常，且要求响应已提交。
     *     沿 cause 链按消息判断会把 JDBC、Redis、下游 HTTP 连接断开误判为客户端断开，返回 200 空响应。</li>
     * </ul>
     *
     * @param ex 异常
     * @param responseCommitted 响应是否已提交
     * @return 是否客户端断开
     */
    static boolean isClientAbort(Throwable ex, boolean responseCommitted) {
        int depth = 0;
        for (Throwable current = ex; current != null && depth < 16; current = current.getCause(), depth++) {
            if (current instanceof AsyncRequestNotUsableException) {
                return true;
            }
            String name = current.getClass().getName();
            if ("org.apache.catalina.connector.ClientAbortException".equals(name)
                    || "org.eclipse.jetty.io.EofException".equals(name)) {
                return true;
            }
            if (current.getCause() == current) {
                break;
            }
        }
        if (responseCommitted && ex instanceof IOException && ex.getMessage() != null) {
            String message = ex.getMessage().toLowerCase(java.util.Locale.ROOT);
            return message.contains("broken pipe") || message.contains("connection reset by peer");
        }
        return false;
    }

    /**
     * 返回约束违规路径的最后一个节点名，不对外暴露方法名与参数位置。
     */
    static String leafName(ConstraintViolation<?> violation) {
        Path path = violation.getPropertyPath();
        String leaf = "";
        if (path != null) {
            for (Path.Node node : path) {
                // 容器元素节点名形如 <list element>、<map value>，取其所属的属性名
                if (node.getName() != null && !node.getName().isBlank() && !node.getName().startsWith("<")) {
                    leaf = node.getName();
                }
            }
        }
        return leaf;
    }

    private static ErrorCode errorCodeFor(HttpStatusCode statusCode) {
        HttpStatus status = HttpStatus.resolve(statusCode.value());
        return ErrorCodeConventions.forHttpStatus(statusCode.value(),
                status == null ? null : status.name(), status == null ? null : status.getReasonPhrase());
    }

    /**
     * 构造只带错误码默认文案的失败响应。
     */
    private Result<Void> failure(ErrorCode errorCode) {
        return Result.failure(errorCode, messageResolver.resolve(errorCode));
    }

    /**
     * 构造 400 失败响应。
     */
    private Result<Void> badRequest(String message) {
        return Result.failure(CommonErrorCode.BAD_REQUEST, message);
    }

    /**
     * 记录参数校验失败字段，仅输出字段路径，不输出用户输入值。
     */
    private void logValidation(HttpServletRequest request, List<String> fields) {
        log.debug("Request validation failed: method={}, path={}, fields={}",
                request.getMethod(), request.getRequestURI(),
                fields.isEmpty() ? "<global>" : String.join(",", fields));
    }

    /**
     * 把字段校验错误拼成单行提示。
     */
    private String fieldErrorMessage(List<FieldError> fieldErrors) {
        return fieldErrors.stream()
                .map(error -> validationField(error.getField(), error.getDefaultMessage()))
                .collect(Collectors.joining(VALIDATION_SEPARATOR));
    }

    /**
     * 单条字段提示的拼接方式也走消息资源，便于按语言调整"字段名 + 校验消息"的排列。
     *
     * <p>字段级校验消息本身由 Bean Validation 产生，已经支持 {@code ValidationMessages.properties} 国际化，
     * 这里不重复翻译，只负责拼接格式。</p>
     */
    private String validationField(String field, String message) {
        String text = message == null ? "" : message;
        if (field == null || field.isBlank()) {
            return text;
        }
        return messageResolver.resolve(ChaosMessageKeys.VALIDATION_FIELD, field + " " + text, field, text);
    }

    private static boolean isSecurityException(Throwable ex) {
        return matchesExceptionType(ex, SECURITY_EXCEPTION_TYPES);
    }

    private static boolean matchesExceptionType(Throwable ex, Set<String> types) {
        for (Class<?> type = ex.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            if (types.contains(type.getName())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 将业务错误码映射为 HTTP 状态码。
     */
    private HttpStatus resolveStatus(ChaosException ex) {
        ErrorCode errorCode = ex.errorCode();
        String code = errorCode == null ? null : errorCode.code();
        // 内置码不走业务映射：限流、方法错误、内部故障等必须保持各自的 HTTP 语义
        if (!(errorCode instanceof CommonErrorCode) && statusMapper != null && code != null) {
            HttpStatus mapped = statusMapper.resolve(code);
            if (mapped != null) {
                return mapped;
            }
        }
        // 与 WebFlux 栈共用同一约定：语义后缀决定状态，未匹配的业务拒绝为 400 而不是 500
        HttpStatus status = HttpStatus.resolve(ErrorCodeConventions.httpStatus(code, ex instanceof BizException));
        return status == null ? HttpStatus.INTERNAL_SERVER_ERROR : status;
    }
}
