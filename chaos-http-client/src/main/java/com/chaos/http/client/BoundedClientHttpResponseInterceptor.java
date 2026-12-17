package com.chaos.http.client;

import com.chaos.core.io.BoundedStreams;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;
import java.util.function.Supplier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

/**
 * 有界响应体拦截器：限制下游 HTTP 响应的最大可读取字节数，防止超大响应导致内存溢出。
 *
 * <p>基于 {@link BoundedStreams#read(InputStream, long, Supplier)} 在超过上限时立即拒绝并关闭底层响应流；
 * 未超限时将已读取的字节缓存为可消费的 {@link ClientHttpResponse} 交给后续消息转换器解析。</p>
 *
 * @author Michael
 * @since 4.3.0
 */
public final class BoundedClientHttpResponseInterceptor implements ClientHttpRequestInterceptor {

    private final int maxResponseBytes;

    private final Supplier<? extends RuntimeException> overflowException;

    /**
     * 创建使用默认超限异常（{@link IllegalStateException}）的有界响应拦截器。
     *
     * @param maxResponseBytes 允许读取的最大响应字节数，必须为正数
     */
    public BoundedClientHttpResponseInterceptor(int maxResponseBytes) {
        this(maxResponseBytes, () -> new IllegalStateException("服务响应超过上限"));
    }

    /**
     * 创建可自定义超限异常的有界响应拦截器。
     *
     * @param maxResponseBytes 允许读取的最大响应字节数，必须为正数
     * @param overflowException 响应体超过上限时抛出的异常工厂
     */
    public BoundedClientHttpResponseInterceptor(
            int maxResponseBytes,
            Supplier<? extends RuntimeException> overflowException) {
        if (maxResponseBytes <= 0) {
            throw new IllegalArgumentException("响应上限必须为正数");
        }
        this.maxResponseBytes = maxResponseBytes;
        this.overflowException = Objects.requireNonNull(overflowException, "overflowException must not be null");
    }

    /**
     * 返回当前拦截器允许的最大响应字节数。
     *
     * @return 最大响应字节数
     */
    public int maxResponseBytes() {
        return maxResponseBytes;
    }

    @Override
    public ClientHttpResponse intercept(
            HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
        ClientHttpResponse response = execution.execute(request, body);
        return wrap(response);
    }

    private ClientHttpResponse wrap(ClientHttpResponse delegate) throws IOException {
        byte[] bytes;
        try {
            InputStream stream = delegate.getBody();
            bytes = stream == null
                    ? new byte[0]
                    : BoundedStreams.read(stream, maxResponseBytes, overflowException);
        } catch (RuntimeException | IOException ex) {
            delegate.close();
            throw ex;
        }
        return new BoundedClientHttpResponse(delegate, bytes);
    }

    private static final class BoundedClientHttpResponse implements ClientHttpResponse {

        private final ClientHttpResponse delegate;

        private final byte[] bytes;

        private BoundedClientHttpResponse(ClientHttpResponse delegate, byte[] bytes) {
            this.delegate = delegate;
            this.bytes = bytes;
        }

        @Override
        public HttpStatusCode getStatusCode() throws IOException {
            return delegate.getStatusCode();
        }

        @Override
        public String getStatusText() throws IOException {
            return delegate.getStatusText();
        }

        @Override
        public void close() {
            delegate.close();
        }

        @Override
        public InputStream getBody() {
            return new ByteArrayInputStream(bytes);
        }

        @Override
        public HttpHeaders getHeaders() {
            return delegate.getHeaders();
        }
    }
}
