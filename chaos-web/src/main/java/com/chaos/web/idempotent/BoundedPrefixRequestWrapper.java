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
 * 有界前缀可重复读取请求包装器（供幂等载荷摘要计算与后续 {@code @RequestBody} 反序列化共享）。
 *
 * <p>最多预读 {@value #MAX_PREFIX_BYTES} 字节进入内存；若请求体超过上限，已读前缀与底层剩余输入流通过
 * {@link SequenceInputStream} 无缝拼接，既保证摘要计算有界安全，又不破坏大报文正常消费。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
final class BoundedPrefixRequestWrapper extends HttpServletRequestWrapper {

    static final int MAX_PREFIX_BYTES = 64 * 1024;

    private final byte[] cachedPrefix;

    private final ServletInputStream rawInputStream;

    private ServletInputStream replayableStream;

    private BufferedReader reader;

    BoundedPrefixRequestWrapper(HttpServletRequest request) throws IOException {
        super(request);
        this.rawInputStream = request.getInputStream();
        this.cachedPrefix = this.rawInputStream.readNBytes(MAX_PREFIX_BYTES);
    }

    byte[] getCachedPrefix() {
        return cachedPrefix.clone();
    }

    @Override
    public ServletInputStream getInputStream() {
        if (replayableStream == null) {
            InputStream combined = new SequenceInputStream(new ByteArrayInputStream(cachedPrefix), rawInputStream);
            replayableStream = new DelegatingServletInputStream(combined);
        }
        return replayableStream;
    }

    @Override
    public BufferedReader getReader() {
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
