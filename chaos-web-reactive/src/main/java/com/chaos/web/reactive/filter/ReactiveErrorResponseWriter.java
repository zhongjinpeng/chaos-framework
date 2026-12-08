package com.chaos.web.reactive.filter;

import com.chaos.core.exception.ErrorCode;
import com.chaos.core.result.ApiResultJson;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.ResourceBundle;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.MessageSource;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * WebFlux 过滤器边界统一 {@code ApiResult} JSON 错误响应写入器。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ReactiveErrorResponseWriter {

    private static final String BUNDLE = "com.chaos.core.i18n.messages.chaos-core";
    private static final ConcurrentHashMap<Locale, Optional<ResourceBundle>> BUNDLES = new ConcurrentHashMap<>();

    private ReactiveErrorResponseWriter() {
    }

    /**
     * 向响应写入统一格式的 JSON 错误结构。
     */
    public static Mono<Void> write(ServerWebExchange exchange, HttpStatus status, ErrorCode errorCode) {
        return write(exchange, status, errorCode, null);
    }

    /**
     * 向响应写入统一格式的 JSON 错误结构（优先查询应用 {@link MessageSource}）。
     *
     * @param exchange 当前响应式请求上下文
     * @param status HTTP 状态码
     * @param errorCode 错误码
     * @param messageSource 可选应用消息源，可为 {@code null}
     * @return 异步写入结果
     */
    public static Mono<Void> write(
            ServerWebExchange exchange, HttpStatus status, ErrorCode errorCode, MessageSource messageSource) {
        if (exchange.getResponse().isCommitted()) {
            return Mono.empty();
        }
        exchange.getResponse().setStatusCode(status);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        String body = ApiResultJson.failure(
                errorCode, localize(errorCode, exchange, messageSource), ReactiveRequestContext.traceId(exchange));
        DataBuffer buffer = exchange.getResponse().bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8));
        return exchange.getResponse().writeWith(Mono.just(buffer));
    }

    /**
     * 按请求区域设置从 {@code chaos-core} 资源包解析错误码提示文案。
     */
    public static String localize(ErrorCode errorCode, ServerWebExchange exchange) {
        return localize(errorCode, exchange, null);
    }

    /**
     * 按请求区域设置优先从应用 {@link MessageSource}、再回退 {@code chaos-core} 资源包解析错误码文案。
     *
     * @param errorCode 错误码
     * @param exchange 当前请求交换上下文，可为 {@code null}
     * @param messageSource 可选应用消息源，可为 {@code null}
     * @return 国际化错误文案
     */
    public static String localize(ErrorCode errorCode, ServerWebExchange exchange, MessageSource messageSource) {
        if (errorCode == null) {
            return "";
        }
        String key = errorCode.messageKey();
        if (key == null || key.isBlank()) {
            return errorCode.message();
        }
        Locale locale = resolveLocale(exchange);
        String fromMessageSource = lookupMessageSource(messageSource, key, locale);
        if (fromMessageSource != null) {
            return fromMessageSource;
        }
        String fromBundle = lookupBundle(key, locale);
        return fromBundle != null ? fromBundle : errorCode.message();
    }

    /**
     * 解析异常携带的自定义消息或消息 key；当消息为空或与错误码默认文案一致时按 {@link ErrorCode#messageKey()} 解析。
     *
     * @param errorCode 错误码
     * @param messageOrKey 异常携带的文案或消息 key
     * @param exchange 当前请求交换上下文，可为 {@code null}
     * @param messageSource 可选应用消息源，可为 {@code null}
     * @return 国际化后的最终文案
     */
    public static String localize(
            ErrorCode errorCode, String messageOrKey, ServerWebExchange exchange, MessageSource messageSource) {
        if (messageOrKey == null
                || messageOrKey.isBlank()
                || (errorCode != null && Objects.equals(messageOrKey, errorCode.message()))) {
            return localize(errorCode, exchange, messageSource);
        }
        Locale locale = resolveLocale(exchange);
        String fromMessageSource = lookupMessageSource(messageSource, messageOrKey, locale);
        if (fromMessageSource != null) {
            return fromMessageSource;
        }
        String fromBundle = lookupBundle(messageOrKey, locale);
        return fromBundle != null ? fromBundle : messageOrKey;
    }

    private static Locale resolveLocale(ServerWebExchange exchange) {
        if (exchange == null || exchange.getLocaleContext() == null) {
            return Locale.ROOT;
        }
        Locale locale = exchange.getLocaleContext().getLocale();
        return locale != null ? locale : Locale.ROOT;
    }

    private static String lookupMessageSource(MessageSource messageSource, String key, Locale locale) {
        if (messageSource == null || key == null || key.isBlank()) {
            return null;
        }
        try {
            return messageSource.getMessage(key, null, null, locale);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String lookupBundle(String key, Locale locale) {
        Locale normalized = normalizeBundleLocale(locale);
        return BUNDLES.computeIfAbsent(normalized, ReactiveErrorResponseWriter::loadBundle)
                .filter(bundle -> bundle.containsKey(key))
                .map(bundle -> bundle.getString(key))
                .orElse(null);
    }

    /**
     * 将外部不可信 Accept-Language 归一化到内置资源包支持的有限 Locale 集合，防止无界缓存 OOM。
     */
    private static Locale normalizeBundleLocale(Locale locale) {
        if (locale == null) {
            return Locale.ROOT;
        }
        String language = locale.getLanguage();
        if ("zh".equalsIgnoreCase(language)) {
            return "CN".equalsIgnoreCase(locale.getCountry()) ? Locale.SIMPLIFIED_CHINESE : Locale.CHINESE;
        }
        if ("en".equalsIgnoreCase(language)) {
            return Locale.ENGLISH;
        }
        return Locale.ROOT;
    }

    private static Optional<ResourceBundle> loadBundle(Locale locale) {
        try {
            return Optional.of(ResourceBundle.getBundle(
                    BUNDLE,
                    locale,
                    ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES)));
        } catch (java.util.MissingResourceException ex) {
            return Optional.empty();
        }
    }
}
