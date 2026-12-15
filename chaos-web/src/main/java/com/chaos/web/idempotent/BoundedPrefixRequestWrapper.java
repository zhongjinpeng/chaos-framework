package com.chaos.web.idempotent;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.SequenceInputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * 有界可重复读取请求包装器（供幂等载荷摘要计算与后续 {@code @RequestBody} 反序列化共享）。
 *
 * <p>惰性预读：只有幂等拦截器需要计算载荷摘要时（{@link #getCachedPrefix()}）才读取请求体，
 * 非幂等接口直接读取原始输入流，不额外缓存。预读最多"上限 + 1"字节：请求体不超过上限时缓存的就是完整请求体，
 * 摘要覆盖全部载荷；超过上限时 {@link #isOverflowed()} 为 {@code true}，由幂等拦截器明确拒绝（413），
 * 不再只对前缀求摘要。已读部分与底层剩余输入流通过 {@link SequenceInputStream} 拼接。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
final class BoundedPrefixRequestWrapper extends HttpServletRequestWrapper {

    static final int DEFAULT_MAX_BYTES = 1024 * 1024;

    private final int limit;

    private byte[] cachedPrefix;

    private boolean overflowed;

    private boolean passthrough;

    private ServletInputStream replayableStream;

    private BufferedReader reader;

    BoundedPrefixRequestWrapper(HttpServletRequest request) {
        this(request, DEFAULT_MAX_BYTES);
    }

    BoundedPrefixRequestWrapper(HttpServletRequest request, int maxBytes) {
        super(request);
        this.limit = Math.max(1, maxBytes);
    }

    /**
     * 返回已缓存的请求体；{@link #isOverflowed()} 为 {@code false} 时即完整请求体。
     * 请求体在预读前已被直接消费时返回空数组。
     */
    byte[] getCachedPrefix() throws IOException {
        ensureCached();
        return cachedPrefix == null ? new byte[0] : cachedPrefix.clone();
    }

    /**
     * 把已缓存的请求体写入摘要（不复制）；请求体为空时不写入任何内容，包括前缀标记。
     *
     * @param digest 摘要
     * @param marker 请求体非空时先写入的分隔标记
     */
    void updateDigest(java.security.MessageDigest digest, byte[] marker) throws IOException {
        ensureCached();
        if (cachedPrefix == null || cachedPrefix.length == 0) {
            return;
        }
        digest.update(marker);
        digest.update(cachedPrefix);
    }

    /**
     * 请求体是否超过摘要上限。
     */
    boolean isOverflowed() throws IOException {
        ensureCached();
        return overflowed;
    }

    private void ensureCached() throws IOException {
        if (cachedPrefix != null || passthrough) {
            return;
        }
        cachedPrefix = super.getInputStream().readNBytes(limit + 1);
        overflowed = cachedPrefix.length > limit;
    }

    @Override
    public ServletInputStream getInputStream() throws IOException {
        if (replayableStream == null) {
            if (cachedPrefix == null) {
                // 没有人要求摘要：直接交出原始输入流，不再缓存
                passthrough = true;
                return super.getInputStream();
            }
            InputStream combined = new SequenceInputStream(new ByteArrayInputStream(cachedPrefix), super.getInputStream());
            replayableStream = new DelegatingServletInputStream(combined);
        }
        return replayableStream;
    }

    @Override
    public BufferedReader getReader() throws IOException {
        if (reader == null) {
            String encoding = getCharacterEncoding();
            Charset charset = (encoding == null || encoding.isBlank())
                    ? StandardCharsets.UTF_8
                    : Charset.forName(encoding);
            reader = new BufferedReader(new InputStreamReader(getInputStream(), charset));
        }
        return reader;
    }

    private static final class DelegatingServletInputStream extends ServletInputStream {

        private final InputStream source;

        private boolean finished;

        private DelegatingServletInputStream(InputStream source) {
            this.source = source;
        }

        @Override
        public int read() throws IOException {
            int data = source.read();
            if (data == -1) {
                finished = true;
            }
            return data;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int count = source.read(b, off, len);
            if (count == -1) {
                finished = true;
            }
            return count;
        }

        @Override
        public boolean isFinished() {
            return finished;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            throw new UnsupportedOperationException("Async ReadListener is not supported on cached prefix stream");
        }

        @Override
        public void close() throws IOException {
            source.close();
        }
    }
}
