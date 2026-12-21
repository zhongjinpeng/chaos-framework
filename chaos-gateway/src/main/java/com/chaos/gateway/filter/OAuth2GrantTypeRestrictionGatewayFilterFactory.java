package com.chaos.gateway.filter;

import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * 登录代理路由的 OAuth2 授权类型白名单过滤器。
 *
 * <p>登录路由常与 {@link OAuth2ClientAuthenticationGatewayFilterFactory} 组合使用，替调用方注入保密客户端凭据。
 * 若不限制授权类型，外部调用方可能借该路由提交 {@code client_credentials} 换取无用户身份令牌。本过滤器只放行
 * 白名单内的授权类型，其余请求直接在网关按标准 OAuth2 错误响应拒绝，不会转发到授权服务。</p>
 *
 * <p>用法：{@code - OAuth2GrantTypeRestriction=password,refresh_token}，应置于
 * {@code OAuth2ClientAuthentication} 之前，确保被拒绝的请求不会携带注入的客户端凭据。</p>
 *
 * <p>安全边界：</p>
 * <ul>
 *     <li>只接受 {@code POST} + {@code application/x-www-form-urlencoded}，并拒绝 URL 查询参数，防止
 *     Servlet 侧合并查询串与表单体产生参数夹带绕过；</li>
 *     <li>表单中必须恰好存在一个 {@code grant_type}，重复参数一律拒绝；</li>
 *     <li>请求体超过上限（默认 {@value #MAX_BODY_BYTES} 字节）直接返回 413，避免网关无界缓冲请求体。</li>
 * </ul>
 *
 * @author Michael
 * @since 4.3.0
 */
public class OAuth2GrantTypeRestrictionGatewayFilterFactory
        extends AbstractGatewayFilterFactory<OAuth2GrantTypeRestrictionGatewayFilterFactory.Config> {

    /**
     * 令牌请求体默认上限（16 KiB）；正常登录与刷新表单远小于该值。
     */
    static final int MAX_BODY_BYTES = 16 * 1024;

    private static final String GRANT_TYPE = "grant_type";

    /**
     * 以 {@link Config} 作为路由配置的绑定类型。
     */
    public OAuth2GrantTypeRestrictionGatewayFilterFactory() {
        super(Config.class);
    }

    @Override
    public ShortcutType shortcutType() {
        return ShortcutType.GATHER_LIST;
    }

    @Override
    public List<String> shortcutFieldOrder() {
        return List.of("grantTypes");
    }

    /**
     * 构建按白名单校验 {@code grant_type} 的网关过滤器。
     *
     * <p>非 POST 返回 405，带查询参数、非表单内容类型或非法编码返回 400 {@code invalid_request}，
     * 请求体超限返回 413，{@code grant_type} 缺失、重复或不在白名单内返回 400 {@code unsupported_grant_type}。</p>
     *
     * @param config 路由允许的 OAuth2 授权类型白名单
     * @return 在转发前严格校验请求方法、参数来源、内容类型、大小与授权类型的网关过滤器
     * @throws IllegalArgumentException 配置中没有任何非空白授权类型或最大字节数非正时抛出
     */
    @Override
    public GatewayFilter apply(Config config) {
        Set<String> allowed = new LinkedHashSet<>();
        if (config != null && config.getGrantTypes() != null) {
            for (String grantType : config.getGrantTypes()) {
                if (grantType != null && !grantType.isBlank()) {
                    allowed.add(grantType.trim());
                }
            }
        }
        if (allowed.isEmpty()) {
            throw new IllegalArgumentException("OAuth2GrantTypeRestriction 至少需要配置一个允许的 grant_type");
        }
        int maxBodyBytes = config.getMaxBodyBytes();
        if (maxBodyBytes <= 0) {
            throw new IllegalArgumentException("OAuth2GrantTypeRestriction maxBodyBytes 必须为正数");
        }
        Set<String> allowedGrantTypes = Set.copyOf(allowed);
        return (exchange, chain) -> {
            ServerHttpRequest request = exchange.getRequest();
            if (!HttpMethod.POST.equals(request.getMethod())) {
                return reject(
                        exchange,
                        HttpStatus.METHOD_NOT_ALLOWED,
                        "invalid_request",
                        "token endpoint requires POST");
            }
            if (!request.getQueryParams().isEmpty()) {
                return reject(
                        exchange,
                        HttpStatus.BAD_REQUEST,
                        "invalid_request",
                        "parameters must be sent in the form body");
            }
            MediaType contentType = request.getHeaders().getContentType();
            if (contentType == null
                    || !MediaType.APPLICATION_FORM_URLENCODED.isCompatibleWith(contentType)) {
                return reject(
                        exchange,
                        HttpStatus.BAD_REQUEST,
                        "invalid_request",
                        "content type must be application/x-www-form-urlencoded");
            }
            Charset charset = contentType.getCharset() == null
                    ? StandardCharsets.UTF_8
                    : contentType.getCharset();

            return readBody(request, maxBodyBytes)
                    .flatMap(body -> {
                        if (body.isEmpty()) {
                            return reject(
                                    exchange,
                                    HttpStatus.CONTENT_TOO_LARGE,
                                    "invalid_request",
                                    "request body is too large");
                        }
                        byte[] bytes = body.get();
                        List<String> grantTypes;
                        try {
                            grantTypes = formValues(new String(bytes, charset), GRANT_TYPE, charset);
                        } catch (IllegalArgumentException ex) {
                            return reject(
                                    exchange,
                                    HttpStatus.BAD_REQUEST,
                                    "invalid_request",
                                    "form body contains invalid percent encoding");
                        }
                        if (grantTypes.size() != 1 || !allowedGrantTypes.contains(grantTypes.getFirst())) {
                            return reject(
                                    exchange,
                                    HttpStatus.BAD_REQUEST,
                                    "unsupported_grant_type",
                                    "grant_type is not allowed on this endpoint");
                        }
                        return chain.filter(exchange.mutate().request(replayBody(exchange, bytes)).build());
                    });
        };
    }

    private static Mono<Optional<byte[]>> readBody(ServerHttpRequest request, int maxBodyBytes) {
        return DataBufferUtils.join(request.getBody(), maxBodyBytes)
                .map(buffer -> {
                    try {
                        byte[] bytes = new byte[buffer.readableByteCount()];
                        buffer.read(bytes);
                        return Optional.of(bytes);
                    } finally {
                        DataBufferUtils.release(buffer);
                    }
                })
                .defaultIfEmpty(Optional.of(new byte[0]))
                .onErrorResume(DataBufferLimitException.class, ex -> Mono.just(Optional.empty()));
    }

    private static List<String> formValues(String form, String name, Charset charset) {
        List<String> values = new ArrayList<>();
        if (form.isEmpty()) {
            return values;
        }
        for (String pair : form.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int index = pair.indexOf('=');
            String key = URLDecoder.decode(index < 0 ? pair : pair.substring(0, index), charset);
            if (name.equals(key)) {
                values.add(index < 0 ? "" : URLDecoder.decode(pair.substring(index + 1), charset));
            }
        }
        return values;
    }

    private static ServerHttpRequest replayBody(ServerWebExchange exchange, byte[] bytes) {
        return new ServerHttpRequestDecorator(exchange.getRequest()) {
            @Override
            public HttpHeaders getHeaders() {
                HttpHeaders headers = new HttpHeaders();
                headers.putAll(super.getHeaders());
                headers.remove(HttpHeaders.TRANSFER_ENCODING);
                headers.setContentLength(bytes.length);
                return headers;
            }

            @Override
            public Flux<DataBuffer> getBody() {
                return Flux.defer(() -> Flux.just(exchange.getResponse().bufferFactory().wrap(bytes)));
            }
        };
    }

    private static Mono<Void> reject(
            ServerWebExchange exchange, HttpStatus status, String error, String description) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        response.getHeaders().setCacheControl("no-store");
        byte[] body = ("{\"error\":\"" + error + "\",\"error_description\":\"" + description + "\"}")
                .getBytes(StandardCharsets.UTF_8);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(body)));
    }

    /**
     * 过滤器的路由配置。
     */
    public static class Config {

        /**
         * 允许通过的 {@code grant_type} 白名单（例如 {@code password}、{@code refresh_token}）；空白项在装配时忽略。
         */
        private List<String> grantTypes = new ArrayList<>();

        /**
         * 允许缓冲的最大表单请求体字节数，默认 {@value #MAX_BODY_BYTES} 字节（16 KiB）。
         */
        private int maxBodyBytes = MAX_BODY_BYTES;

        public List<String> getGrantTypes() {
            return grantTypes;
        }

        public void setGrantTypes(List<String> grantTypes) {
            this.grantTypes = grantTypes == null ? new ArrayList<>() : grantTypes;
        }

        public int getMaxBodyBytes() {
            return maxBodyBytes;
        }

        public void setMaxBodyBytes(int maxBodyBytes) {
            this.maxBodyBytes = maxBodyBytes;
        }
    }
}
