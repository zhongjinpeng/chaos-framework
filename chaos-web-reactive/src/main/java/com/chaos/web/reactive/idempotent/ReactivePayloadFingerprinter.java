package com.chaos.web.reactive.idempotent;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.util.MultiValueMap;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * 响应式幂等载荷指纹计算器，语义与 Servlet 栈 {@code IdempotentInterceptor} 的载荷摘要一致。
 *
 * <p>指纹为查询串、表单参数与请求体前缀的 SHA-256：</p>
 * <ul>
 *     <li>JSON / XML / {@code text/*} 请求体最多预读 {@value #MAX_PREFIX_BYTES} 字节参与摘要；预读的数据块与剩余
 *     请求体按原顺序重新拼接后交给下游，超大请求体不会被整体缓存；</li>
 *     <li>{@code application/x-www-form-urlencoded} 通过 {@link ServerWebExchange#getFormData()} 读取（结果被缓存，
 *     下游仍可读取表单）；</li>
 *     <li>{@code multipart/} 与其他二进制类型只对查询串做摘要，不读取请求体。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
final class ReactivePayloadFingerprinter {

    /**
     * 参与摘要的请求体前缀上限，与 Servlet 栈一致。
     */
    static final int MAX_PREFIX_BYTES = 64 * 1024;

    private ReactivePayloadFingerprinter() {
    }

    /**
     * 计算指纹后以（可能替换了请求体的）exchange 与指纹继续处理。
     *
     * @param exchange 当前请求
     * @param next 后续处理，参数为替换后的 exchange 与十六进制指纹
     * @return 处理完成信号
     */
    static Mono<Void> fingerprint(ServerWebExchange exchange, BiFunction<ServerWebExchange, String, Mono<Void>> next) {
        ServerHttpRequest request = exchange.getRequest();
        String query = request.getURI().getRawQuery();
        MediaType contentType = request.getHeaders().getContentType();
        if (contentType != null && MediaType.APPLICATION_FORM_URLENCODED.includes(contentType)) {
            return exchange.getFormData()
                    .flatMap(form -> next.apply(exchange, digest(query, form, new byte[0])));
        }
        if (!isBodyCacheable(contentType)) {
            return next.apply(exchange, digest(query, null, new byte[0]));
        }
        return Flux.defer(() -> request.getBody().bufferUntil(new PrefixBoundary()))
                .switchOnFirst((signal, chunks) -> {
                    if (signal.isOnError()) {
                        return Mono.error(signal.getThrowable());
                    }
                    List<DataBuffer> first = signal.hasValue() ? signal.get() : List.of();
                    byte[] prefix = copyPrefix(first);
                    Flux<DataBuffer> body = chunks.concatMapIterable(Function.identity());
                    ServerHttpRequest decorated = new ServerHttpRequestDecorator(request) {
                        @Override
                        public Flux<DataBuffer> getBody() {
                            return body;
                        }
                    };
                    return next.apply(exchange.mutate().request(decorated).build(), digest(query, null, prefix));
                })
                .doOnDiscard(DataBuffer.class, DataBufferUtils::release)
                .doOnDiscard(List.class, ReactivePayloadFingerprinter::releaseAll)
                .then();
    }

    static boolean isBodyCacheable(MediaType contentType) {
        if (contentType == null) {
            return false;
        }
        String type = contentType.getType().toLowerCase(Locale.ROOT);
        String subtype = contentType.getSubtype().toLowerCase(Locale.ROOT);
        if ("multipart".equals(type)) {
            return false;
        }
        return subtype.contains("json") || "text".equals(type) || subtype.contains("xml");
    }

    private static byte[] copyPrefix(List<DataBuffer> buffers) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(MAX_PREFIX_BYTES, 1024));
        for (DataBuffer buffer : buffers) {
            if (out.size() >= MAX_PREFIX_BYTES) {
                break;
            }
            // readableByteBuffers 返回只读视图，不移动数据块读指针，下游仍能完整读取
            try (DataBuffer.ByteBufferIterator iterator = buffer.readableByteBuffers()) {
                while (iterator.hasNext() && out.size() < MAX_PREFIX_BYTES) {
                    ByteBuffer view = iterator.next();
                    int length = Math.min(view.remaining(), MAX_PREFIX_BYTES - out.size());
                    byte[] chunk = new byte[length];
                    view.get(chunk);
                    out.write(chunk, 0, length);
                }
            }
        }
        return out.toByteArray();
    }

    private static String digest(String query, MultiValueMap<String, String> form, byte[] body) {
        ByteArrayOutputStream material = new ByteArrayOutputStream(256);
        if (query != null && !query.isEmpty()) {
            writeUtf8(material, "q=" + query + ";");
        }
        if (form != null && !form.isEmpty()) {
            Map<String, List<String>> sorted = new TreeMap<>(form);
            sorted.forEach((name, values) -> writeUtf8(material,
                    "p:" + name + "=" + (values == null ? "" : values.toString()) + ";"));
        }
        if (body.length > 0) {
            writeUtf8(material, "b=");
            material.write(body, 0, body.length);
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(material.toByteArray()));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }

    private static void writeUtf8(ByteArrayOutputStream out, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        out.write(bytes, 0, bytes.length);
    }

    private static void releaseAll(List<?> items) {
        for (Object item : items) {
            if (item instanceof DataBuffer buffer) {
                DataBufferUtils.release(buffer);
            }
        }
    }

    /**
     * 累计字节数达到上限前把数据块攒成第一批；达到上限后每个数据块单独成批，直接透传。
     */
    private static final class PrefixBoundary implements Predicate<DataBuffer> {

        private long total;

        @Override
        public boolean test(DataBuffer buffer) {
            total += buffer.readableByteCount();
            return total >= MAX_PREFIX_BYTES;
        }
    }
}
