package com.chaos.web.reactive.xss;

import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.xss.XssSanitizer;
import com.chaos.web.reactive.filter.ReactiveErrorResponseWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ServerWebExchangeDecorator;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * WebFlux 响应式 XSS 防护与基础安全响应头过滤器。
 *
 * <p>始终补齐 {@code X-Content-Type-Options}、{@code X-Frame-Options}、{@code Referrer-Policy} 响应头；
 * 输入处理按 {@link ReactiveXssMode}：</p>
 * <ul>
 *     <li>{@link ReactiveXssMode#REJECT}（默认）：查询参数经 {@link XssSanitizer#containsMarkup(String)} 检测（标签起始、
 *     {@code on*=} 事件属性、脚本伪协议，先解码字符实体并去除空白），命中时返回 {@code 400}；</li>
 *     <li>{@link ReactiveXssMode#ESCAPE}：与 Servlet {@code XssRequestWrapper} 使用同一 {@link XssSanitizer#escape(String)}
 *     规则，转义查询参数、表单参数与非协议请求头后继续处理。</li>
 * </ul>
 *
 * <p>两种模式都不处理 JSON 请求体；输入端过滤只是纵深防御，输出端仍需按上下文编码。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ReactiveSecurityWebFilter implements WebFilter, Ordered {

    public static final int FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 5;

    private final ReactiveXssMode mode;

    /**
     * 创建拒绝模式（{@link ReactiveXssMode#REJECT}）的过滤器。
     */
    public ReactiveSecurityWebFilter() {
        this(ReactiveXssMode.REJECT);
    }

    /**
     * 创建指定输入处理策略的过滤器。
     *
     * @param mode 输入处理策略，为 {@code null} 时使用 {@link ReactiveXssMode#REJECT}
     */
    public ReactiveSecurityWebFilter(ReactiveXssMode mode) {
        this.mode = mode == null ? ReactiveXssMode.REJECT : mode;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        if (mode == ReactiveXssMode.REJECT && hasDangerousQueryParam(exchange)) {
            return ReactiveErrorResponseWriter.write(
                    exchange, HttpStatus.BAD_REQUEST, CommonErrorCode.BAD_REQUEST);
        }
        HttpHeaders responseHeaders = exchange.getResponse().getHeaders();
        setHeaderIfAbsent(responseHeaders, "X-Content-Type-Options", "nosniff");
        setHeaderIfAbsent(responseHeaders, "X-Frame-Options", "DENY");
        setHeaderIfAbsent(responseHeaders, "Referrer-Policy", "no-referrer");
        if (mode == ReactiveXssMode.ESCAPE) {
            return chain.filter(new EscapingExchange(exchange));
        }
        return chain.filter(exchange);
    }

    private static void setHeaderIfAbsent(HttpHeaders headers, String name, String value) {
        if (!headers.containsHeader(name)) {
            headers.set(name, value);
        }
    }

    @Override
    public int getOrder() {
        return FILTER_ORDER;
    }

    private static boolean hasDangerousQueryParam(ServerWebExchange exchange) {
        return exchange.getRequest().getQueryParams().values().stream()
                .flatMap(List::stream)
                .anyMatch(ReactiveSecurityWebFilter::containsDangerousFragment);
    }

    static boolean containsDangerousFragment(String value) {
        return XssSanitizer.containsMarkup(value);
    }

    private static MultiValueMap<String, String> escapeAll(MultiValueMap<String, String> original) {
        MultiValueMap<String, String> escaped = new LinkedMultiValueMap<>(original.size());
        for (Map.Entry<String, List<String>> entry : original.entrySet()) {
            List<String> values = new ArrayList<>(entry.getValue().size());
            for (String value : entry.getValue()) {
                values.add(XssSanitizer.escape(value));
            }
            escaped.put(entry.getKey(), values);
        }
        return escaped;
    }

    /**
     * 转义查询参数与非协议请求头的请求装饰器；结果惰性计算并缓存。
     */
    private static final class EscapingRequest extends ServerHttpRequestDecorator {

        private MultiValueMap<String, String> queryParams;

        private HttpHeaders headers;

        private EscapingRequest(ServerHttpRequest delegate) {
            super(delegate);
        }

        @Override
        public MultiValueMap<String, String> getQueryParams() {
            if (queryParams == null) {
                queryParams = escapeAll(super.getQueryParams());
            }
            return queryParams;
        }

        @Override
        public HttpHeaders getHeaders() {
            if (headers == null) {
                HttpHeaders original = super.getHeaders();
                HttpHeaders escaped = new HttpHeaders();
                original.forEach((name, values) -> {
                    if (XssSanitizer.isRawHeader(name)) {
                        escaped.put(name, values);
                    } else {
                        escaped.put(name, values.stream().map(XssSanitizer::escape).toList());
                    }
                });
                headers = HttpHeaders.readOnlyHttpHeaders(escaped);
            }
            return headers;
        }
    }

    /**
     * 同时转义表单参数的交换对象装饰器。
     */
    private static final class EscapingExchange extends ServerWebExchangeDecorator {

        private final ServerHttpRequest request;

        private final Mono<MultiValueMap<String, String>> formData;

        private EscapingExchange(ServerWebExchange delegate) {
            super(delegate);
            this.request = new EscapingRequest(Objects.requireNonNull(delegate.getRequest()));
            this.formData = delegate.getFormData().map(ReactiveSecurityWebFilter::escapeAll).cache();
        }

        @Override
        public ServerHttpRequest getRequest() {
            return request;
        }

        @Override
        public Mono<MultiValueMap<String, String>> getFormData() {
            return formData;
        }
    }
}
