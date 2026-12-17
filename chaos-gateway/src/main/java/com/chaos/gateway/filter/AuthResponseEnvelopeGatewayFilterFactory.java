package com.chaos.gateway.filter;

import com.chaos.core.constant.ChaosHeaders;
import org.reactivestreams.Publisher;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.OrderedGatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponseDecorator;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 面向前端认证路由的统一响应信封包装过滤器。
 *
 * <p>授权服务器继续保持标准 OAuth2 响应契约，仅在网关对外暴露的登录/注销路由挂载本过滤器（{@code - AuthResponseEnvelope}），
 * 将 2xx 成功响应统一包装为 {@code {"code":"0","message":"success","data":...,"traceId":...,"timestamp":...}} 形态，
 * 使前端调用体验与业务微服务 {@code Result<T>} 保持一致；非 2xx 错误响应原样透传。</p>
 *
 * @author Michael
 * @since 4.3.0
 */
public class AuthResponseEnvelopeGatewayFilterFactory
        extends AbstractGatewayFilterFactory<AuthResponseEnvelopeGatewayFilterFactory.Config> {

    /**
     * 响应体默认有界缓冲上限（64 KiB），防止异常超大响应导致网关内存膨胀。
     */
    static final int DEFAULT_MAX_BODY_BYTES = 64 * 1024;

    private final ObjectMapper objectMapper;

    /**
     * 创建认证响应信封过滤器工厂。
     *
     * @param objectMapper 用于保留 OAuth2 响应 JSON 结构的 Jackson 序列化器，为空时使用默认实例
     */
    public AuthResponseEnvelopeGatewayFilterFactory(ObjectMapper objectMapper) {
        super(Config.class);
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
    }

    /**
     * 构建将 2xx 成功 JSON 响应包装为统一信封的网关过滤器。
     *
     * @param config 路由过滤器配置
     * @return 执行在 {@code NettyWriteResponseFilter} 之前的响应包装过滤器
     */
    @Override
    public GatewayFilter apply(Config config) {
        int maxBodyBytes = config != null && config.getMaxBodyBytes() > 0
                ? config.getMaxBodyBytes()
                : DEFAULT_MAX_BODY_BYTES;
        return new OrderedGatewayFilter(
                (exchange, chain) -> {
                    ServerWebExchange decorated = exchange.mutate()
                            .response(new EnvelopeResponse(exchange, objectMapper, maxBodyBytes))
                            .build();
                    return chain.filter(decorated);
                },
                -2);
    }

    /**
     * 认证响应包装路由配置。
     */
    public static class Config {

        /**
         * 允许包装的最大响应体字节数，默认 {@value #DEFAULT_MAX_BODY_BYTES} 字节（64 KiB）。
         */
        private int maxBodyBytes = DEFAULT_MAX_BODY_BYTES;

        public int getMaxBodyBytes() {
            return maxBodyBytes;
        }

        public void setMaxBodyBytes(int maxBodyBytes) {
            this.maxBodyBytes = maxBodyBytes;
        }
    }

    private static final class EnvelopeResponse extends ServerHttpResponseDecorator {

        private final ObjectMapper objectMapper;

        private final int maxBodyBytes;

        private final String traceId;

        private EnvelopeResponse(ServerWebExchange exchange, ObjectMapper objectMapper, int maxBodyBytes) {
            super(exchange.getResponse());
            this.objectMapper = objectMapper;
            this.maxBodyBytes = maxBodyBytes;
            this.traceId = exchange.getAttribute(ChaosHeaders.TRACE_ID);
        }

        @Override
        public HttpHeaders getHeaders() {
            HttpHeaders headers = new HttpHeaders();
            headers.putAll(super.getHeaders());
            headers.remove(HttpHeaders.CONTENT_LENGTH);
            headers.remove(HttpHeaders.TRANSFER_ENCODING);
            headers.setContentType(MediaType.APPLICATION_JSON);
            if (traceId != null && !traceId.isBlank()) {
                headers.set(ChaosHeaders.TRACE_ID, traceId);
            }
            return headers;
        }

        @Override
        public Mono<Void> writeWith(Publisher<? extends DataBuffer> body) {
            if (getStatusCode() != null && !getStatusCode().is2xxSuccessful()) {
                return super.writeWith(body);
            }
            return DataBufferUtils.join(body, maxBodyBytes)
                    .flatMap(buffer -> {
                        byte[] bytes = new byte[buffer.readableByteCount()];
                        buffer.read(bytes);
                        DataBufferUtils.release(buffer);
                        return writeEnvelope(bytes);
                    })
                    .switchIfEmpty(Mono.defer(() -> writeEnvelope(null)));
        }

        @Override
        public Mono<Void> writeAndFlushWith(Publisher<? extends Publisher<? extends DataBuffer>> body) {
            return writeWith(Flux.from(body).flatMapSequential(publisher -> publisher));
        }

        private Mono<Void> writeEnvelope(byte[] responseBody) {
            try {
                ObjectNode envelope = objectMapper.createObjectNode();
                envelope.put("code", "0");
                envelope.put("message", "success");
                envelope.set(
                        "data",
                        responseBody == null || responseBody.length == 0
                                ? objectMapper.nullNode()
                                : objectMapper.readTree(responseBody));
                if (traceId != null && !traceId.isBlank()) {
                    envelope.put("traceId", traceId);
                }
                envelope.put("timestamp", System.currentTimeMillis());
                byte[] output = objectMapper.writeValueAsBytes(envelope);
                DataBuffer wrapped = bufferFactory().wrap(output);
                return super.writeWith(Mono.just(wrapped));
            } catch (Exception exception) {
                return Mono.error(exception);
            }
        }
    }
}
