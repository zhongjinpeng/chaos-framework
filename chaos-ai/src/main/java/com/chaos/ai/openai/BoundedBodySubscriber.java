package com.chaos.ai.openai;

import java.io.ByteArrayOutputStream;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;

/**
 * 有上限的响应体读取：防止异常或恶意的上游返回超大响应把内存打满。
 *
 * <p>{@code truncate=true} 时读满上限即停止并返回已读内容（用于错误响应，只需要前一段用于诊断）；
 * 否则超过上限以 {@link ResponseTooLargeException} 失败。</p>
 *
 * @author Michael
 * @since 4.1.0
 */
final class BoundedBodySubscriber implements HttpResponse.BodySubscriber<byte[]> {

    private final long limit;
    private final boolean truncate;
    private final CompletableFuture<byte[]> result = new CompletableFuture<>();
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    private Flow.Subscription subscription;

    BoundedBodySubscriber(long limit, boolean truncate) {
        this.limit = limit;
        this.truncate = truncate;
    }

    @Override
    public CompletionStage<byte[]> getBody() {
        return result;
    }

    @Override
    public void onSubscribe(Flow.Subscription subscription) {
        this.subscription = subscription;
        subscription.request(Long.MAX_VALUE);
    }

    @Override
    public void onNext(List<ByteBuffer> items) {
        if (result.isDone()) {
            return;
        }
        for (ByteBuffer item : items) {
            int remaining = item.remaining();
            long room = limit - buffer.size();
            if (remaining > room) {
                if (truncate) {
                    byte[] part = new byte[(int) room];
                    item.get(part);
                    buffer.writeBytes(part);
                    result.complete(buffer.toByteArray());
                } else {
                    result.completeExceptionally(new ResponseTooLargeException(limit));
                }
                subscription.cancel();
                return;
            }
            byte[] bytes = new byte[remaining];
            item.get(bytes);
            buffer.writeBytes(bytes);
        }
    }

    @Override
    public void onError(Throwable throwable) {
        result.completeExceptionally(throwable);
    }

    @Override
    public void onComplete() {
        result.complete(buffer.toByteArray());
    }

    /**
     * 响应体超过上限。
     */
    static final class ResponseTooLargeException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        ResponseTooLargeException(long limit) {
            super("response body exceeds " + limit + " bytes");
        }
    }
}
