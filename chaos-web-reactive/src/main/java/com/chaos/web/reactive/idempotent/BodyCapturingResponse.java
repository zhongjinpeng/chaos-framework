package com.chaos.web.reactive.idempotent;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import org.reactivestreams.Publisher;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.http.server.reactive.ServerHttpResponseDecorator;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * 旁路采集响应体的响应包装：不改变写出内容与时机，超过上限或流式响应时停止采集。
 *
 * @author Michael
 * @since 1.0.0
 */
class BodyCapturingResponse extends ServerHttpResponseDecorator {

    private final long maxBodyBytes;

    private final ByteArrayOutputStream captured = new ByteArrayOutputStream(256);

    private boolean overflowed;

    private boolean streaming;

    BodyCapturingResponse(ServerHttpResponse delegate, long maxBodyBytes) {
        super(delegate);
        this.maxBodyBytes = maxBodyBytes;
    }

    @Override
    public Mono<Void> writeWith(Publisher<? extends DataBuffer> body) {
        MediaType contentType = getHeaders().getContentType();
        if (contentType != null && (MediaType.TEXT_EVENT_STREAM.isCompatibleWith(contentType)
                || MediaType.APPLICATION_NDJSON.isCompatibleWith(contentType))) {
            streaming = true;
            return super.writeWith(body);
        }
        return super.writeWith(Flux.from(body).doOnNext(this::capture));
    }

    @Override
    public Mono<Void> writeAndFlushWith(Publisher<? extends Publisher<? extends DataBuffer>> body) {
        streaming = true;
        return super.writeAndFlushWith(body);
    }

    private void capture(DataBuffer buffer) {
        if (overflowed) {
            return;
        }
        int length = buffer.readableByteCount();
        if (captured.size() + (long) length > maxBodyBytes) {
            overflowed = true;
            captured.reset();
            return;
        }
        // 复制到独立数组，不移动原缓冲的读指针
        ByteBuffer copy = ByteBuffer.allocate(length);
        buffer.toByteBuffer(buffer.readPosition(), copy, 0, length);
        captured.write(copy.array(), 0, length);
    }

    boolean isOverflowed() {
        return overflowed;
    }

    boolean isStreaming() {
        return streaming;
    }

    byte[] capturedBody() {
        return captured.toByteArray();
    }
}
