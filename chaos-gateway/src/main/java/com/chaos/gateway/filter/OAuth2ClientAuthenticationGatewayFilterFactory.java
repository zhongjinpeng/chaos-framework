package com.chaos.gateway.filter;

import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.gateway.config.ChaosGatewayProperties;
import com.chaos.core.exception.CommonErrorCode;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferFactory;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;

/**
 * 按注册名称为 OAuth2 token 代理路由注入保密客户端的 Basic 凭据。
 *
 * <p>调用方携带的 Authorization 头会被无条件替换，客户端密钥只保留在 Gateway 服务端。</p>
 *
 * <p>安全约束：注入凭据前先读取请求的 {@code grant_type}（查询参数与表单体），只有恰好一个且属于
 * {@code chaos.gateway.oauth2-clients.<registration>.allowed-grant-types} 时才放行，否则返回 400。
 * 默认不允许 {@code client_credentials}，防止匿名调用方借网关注入的凭据直接以保密客户端身份换取 token。
 * 非空请求体必须是 {@code application/x-www-form-urlencoded}：授权服务器也会解析 multipart，
 * 若放行其他格式，网关与授权服务器看到的 grant_type 可能不同。
 * 表单体最多读取 {@value #MAX_FORM_BYTES} 字节，读取后原样转发给授权服务器。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class OAuth2ClientAuthenticationGatewayFilterFactory
        extends AbstractGatewayFilterFactory<OAuth2ClientAuthenticationGatewayFilterFactory.Config> {

    /**
     * token 请求表单体的最大读取字节数；token 请求通常只有几百字节。
     */
    static final int MAX_FORM_BYTES = 16 * 1024;

    private static final String GRANT_TYPE = "grant_type";

    private final ChaosGatewayProperties properties;

    public OAuth2ClientAuthenticationGatewayFilterFactory(ChaosGatewayProperties properties) {
        super(Config.class);
        this.properties = properties;
    }

    @Override
    public List<String> shortcutFieldOrder() {
        return List.of("registration");
    }

    @Override
    public GatewayFilter apply(Config config) {
        String registration = config == null ? null : config.getRegistration();
        ChaosGatewayProperties.OAuth2Client client = resolveClient(registration);
        String authorizationValue = basicAuthorization(client);
        Set<String> allowedGrantTypes = client.getAllowedGrantTypes().stream()
                .filter(type -> type != null && !type.isBlank())
                .map(String::trim)
                .collect(Collectors.toUnmodifiableSet());
        return (exchange, chain) -> DataBufferUtils.join(exchange.getRequest().getBody(), MAX_FORM_BYTES)
                .map(OAuth2ClientAuthenticationGatewayFilterFactory::readAndRelease)
                .defaultIfEmpty(new byte[0])
                .flatMap(body -> {
                    if (body.length > 0 && !isFormUrlEncoded(exchange)) {
                        // 授权服务器会解析 multipart 等其他格式，网关按 & 切分的结果与之不一致，只能拒绝。
                        return GatewayErrorResponseWriter.write(exchange, HttpStatus.BAD_REQUEST, CommonErrorCode.BAD_REQUEST);
                    }
                    Set<String> grantTypes;
                    try {
                        grantTypes = grantTypes(exchange, body);
                    } catch (IllegalArgumentException ex) {
                        // 非法百分号编码（如 grant_type=%zz）属于客户端错误，不能冒泡成 500。
                        return GatewayErrorResponseWriter.write(exchange, HttpStatus.BAD_REQUEST, CommonErrorCode.BAD_REQUEST);
                    }
                    if (grantTypes.size() != 1 || !allowedGrantTypes.contains(grantTypes.iterator().next())) {
                        return GatewayErrorResponseWriter.write(exchange, HttpStatus.BAD_REQUEST, CommonErrorCode.BAD_REQUEST);
                    }
                    return chain.filter(withClientAuthorization(exchange, authorizationValue, body));
                })
                .onErrorResume(DataBufferLimitException.class,
                        ex -> GatewayErrorResponseWriter.write(exchange, HttpStatus.CONTENT_TOO_LARGE, CommonErrorCode.BAD_REQUEST));
    }

    private static byte[] readAndRelease(DataBuffer buffer) {
        try {
            byte[] bytes = new byte[buffer.readableByteCount()];
            buffer.read(bytes);
            return bytes;
        } finally {
            DataBufferUtils.release(buffer);
        }
    }

    private static boolean isFormUrlEncoded(ServerWebExchange exchange) {
        MediaType contentType = exchange.getRequest().getHeaders().getContentType();
        return contentType != null && MediaType.APPLICATION_FORM_URLENCODED.isCompatibleWith(contentType);
    }

    /**
     * 收集查询参数与 {@code application/x-www-form-urlencoded} 表单体中的全部 grant_type 取值。
     */
    static Set<String> grantTypes(ServerWebExchange exchange, byte[] body) {
        Set<String> values = new LinkedHashSet<>();
        List<String> query = exchange.getRequest().getQueryParams().get(GRANT_TYPE);
        if (query != null) {
            query.forEach(value -> values.add(value == null ? "" : value.trim()));
        }
        if (body.length > 0) {
            for (String pair : new String(body, StandardCharsets.UTF_8).split("&")) {
                int eq = pair.indexOf('=');
                String name = URLDecoder.decode(eq < 0 ? pair : pair.substring(0, eq), StandardCharsets.UTF_8);
                if (GRANT_TYPE.equals(name.trim())) {
                    String value = eq < 0 ? "" : URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                    values.add(value.trim());
                }
            }
        }
        return values;
    }

    private ChaosGatewayProperties.OAuth2Client resolveClient(String registration) {
        if (registration == null || registration.isBlank()) {
            throw configurationException(
                    "OAuth2 客户端认证过滤器缺少注册名称",
                    "路由配置了 OAuth2ClientAuthentication，但没有指定客户端注册名称",
                    "使用 OAuth2ClientAuthentication=<registration>，并配置 chaos.gateway.oauth2-clients.<registration>");
        }
        ChaosGatewayProperties.OAuth2Client client = properties.getOauth2Clients().get(registration);
        if (client == null) {
            throw configurationException(
                    "OAuth2 客户端注册不存在",
                    "路由引用了未配置的 OAuth2 客户端注册：" + registration,
                    "配置 chaos.gateway.oauth2-clients." + registration + ".client-id/client-secret");
        }
        if (client.getClientId() == null || client.getClientId().isBlank()
                || client.getClientSecret() == null || client.getClientSecret().isBlank()) {
            throw configurationException(
                    "OAuth2 客户端注册不完整",
                    "OAuth2 客户端注册 " + registration + " 的 client-id 或 client-secret 为空",
                    "配置 chaos.gateway.oauth2-clients." + registration + ".client-id/client-secret");
        }
        return client;
    }

    private static String basicAuthorization(ChaosGatewayProperties.OAuth2Client client) {
        String credentials = formEncode(client.getClientId()) + ":" + formEncode(client.getClientSecret());
        return "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
    }

    private static String formEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    /**
     * 替换 Authorization 头，并把已读取的表单体重新提供给下游。
     */
    private static ServerWebExchange withClientAuthorization(
            ServerWebExchange exchange,
            String authorizationValue,
            byte[] body) {
        ServerHttpRequest mutated = exchange.getRequest().mutate()
                .headers(headers -> {
                    headers.remove(HttpHeaders.AUTHORIZATION);
                    headers.set(HttpHeaders.AUTHORIZATION, authorizationValue);
                })
                .build();
        DataBufferFactory bufferFactory = exchange.getResponse().bufferFactory();
        ServerHttpRequest replayable = new ServerHttpRequestDecorator(mutated) {
            @Override
            public Flux<DataBuffer> getBody() {
                return body.length == 0 ? Flux.empty() : Flux.defer(() -> Flux.just(bufferFactory.wrap(body)));
            }
        };
        return exchange.mutate().request(replayable).build();
    }

    private static ChaosDiagnosticException configurationException(
            String problem,
            String cause,
            String fix) {
        return new ChaosDiagnosticException(ChaosDiagnostic.of(problem, cause, fix));
    }

    /**
     * 路由过滤器参数。
     */
    public static class Config {

        private String registration;

        public String getRegistration() {
            return registration;
        }

        public void setRegistration(String registration) {
            this.registration = registration;
        }
    }
}
