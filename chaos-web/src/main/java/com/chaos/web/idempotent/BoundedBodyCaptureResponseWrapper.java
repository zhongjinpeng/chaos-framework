package com.chaos.web.idempotent;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * 带内存上限与流式媒体类型熔断保护的 HTTP 响应包装器。
 *
 * <p>与无界扩容的 {@code ContentCachingResponseWrapper} 不同：</p>
 * <ul>
 *     <li>所有输出字节直接写往底层响应输出流，不再把完整响应攒在堆内存里等过滤器结束再拷贝；</li>
 *     <li>当响应 {@code Content-Type} 属于二进制下载流（{@code application/octet-stream}、
 *     {@code application/vnd.openxmlformats*}）或服务端事件流（{@code text/event-stream}）时，立即关闭并释放堆缓冲；</li>
 *     <li>当累计写出字节数超过 {@code maxBodySize} 时，立即停止堆内存拷贝并释放已分配缓冲，彻底消除大文件 POST 导出 OOM 风险。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
final class BoundedBodyCaptureResponseWrapper extends HttpServletResponseWrapper {

    private final long maxBodySize;

    private ByteArrayOutputStream captureBuffer;

    private long totalWrittenBytes;

    private boolean overflowed;

    private boolean streaming;

    private ServletOutputStream teeOutputStream;

    private PrintWriter writer;

    BoundedBodyCaptureResponseWrapper(HttpServletResponse response, long maxBodySize) {
        super(response);
        this.maxBodySize = Math.max(0L, maxBodySize);
        this.streaming = isStreamingContentType(response.getContentType());
        if (!this.streaming && this.maxBodySize > 0) {
            int initialCapacity = (int) Math.min(1024L, this.maxBodySize);
            this.captureBuffer = new ByteArrayOutputStream(initialCapacity);
        }
    }

    @Override
    public void setContentType(String type) {
        super.setContentType(type);
        if (isStreamingContentType(type)) {
            markStreaming();
        }
    }

    @Override
    public void setHeader(String name, String value) {
        super.setHeader(name, value);
        if ("Content-Type".equalsIgnoreCase(name) && isStreamingContentType(value)) {
            markStreaming();
        }
    }

    @Override
    public void addHeader(String name, String value) {
        super.addHeader(name, value);
        if ("Content-Type".equalsIgnoreCase(name) && isStreamingContentType(value)) {
            markStreaming();
        }
    }

    @Override
    public ServletOutputStream getOutputStream() throws IOException {
        if (teeOutputStream == null) {
            ServletOutputStream rawStream = super.getOutputStream();
            teeOutputStream = new TeeServletOutputStream(rawStream);
        }
        return teeOutputStream;
    }

    @Override
    public PrintWriter getWriter() throws IOException {
        if (writer == null) {
            String encoding = getCharacterEncoding();
            Charset charset = (encoding == null || encoding.isBlank())
                    ? StandardCharsets.UTF_8
                    : Charset.forName(encoding);
            writer = new PrintWriter(new OutputStreamWriter(getOutputStream(), charset));
        }
        return writer;
    }

    @Override
    public void flushBuffer() throws IOException {
        flushCapture();
        super.flushBuffer();
    }

    @Override
    public void resetBuffer() {
        super.resetBuffer();
        resetCaptureState();
    }

    @Override
    public void reset() {
        super.reset();
        resetCaptureState();
    }

    void flushCapture() {
        if (writer != null) {
            writer.flush();
        }
    }

    boolean isOverflowed() {
        return overflowed;
    }

    boolean isStreaming() {
        if (!streaming && isStreamingContentType(getContentType())) {
            markStreaming();
        }
        return streaming;
    }

    long getTotalWrittenBytes() {
        return totalWrittenBytes;
    }

    byte[] getCapturedBody() {
        flushCapture();
        if (streaming || overflowed || captureBuffer == null) {
            return new byte[0];
        }
        return captureBuffer.toByteArray();
    }

    static boolean isStreamingContentType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return false;
        }
        String lower = contentType.toLowerCase(Locale.ROOT);
        return lower.contains("application/octet-stream")
                || lower.contains("application/vnd.openxmlformats")
                || lower.contains("text/event-stream");
    }

    private void markStreaming() {
        this.streaming = true;
        this.captureBuffer = null;
    }

    private void markOverflow() {
        this.overflowed = true;
        this.captureBuffer = null;
    }

    private void resetCaptureState() {
        this.totalWrittenBytes = 0L;
        this.overflowed = false;
        this.streaming = isStreamingContentType(getContentType());
        if (!this.streaming && this.maxBodySize > 0) {
            this.captureBuffer = new ByteArrayOutputStream((int) Math.min(1024L, this.maxBodySize));
        } else {
            this.captureBuffer = null;
        }
    }

    private void captureBytes(byte[] bytes, int off, int len) {
        if (len <= 0) {
            return;
        }
        totalWrittenBytes += len;
        if (!streaming && isStreamingContentType(getContentType())) {
            markStreaming();
        }
        if (streaming || overflowed) {
            return;
        }
        if (maxBodySize <= 0 || totalWrittenBytes > maxBodySize || captureBuffer == null) {
            markOverflow();
            return;
        }
        captureBuffer.write(bytes, off, len);
    }

    private void captureSingleByte(int b) {
        totalWrittenBytes += 1L;
        if (!streaming && isStreamingContentType(getContentType())) {
            markStreaming();
        }
        if (streaming || overflowed) {
            return;
        }
        if (maxBodySize <= 0 || totalWrittenBytes > maxBodySize || captureBuffer == null) {
            markOverflow();
            return;
        }
        captureBuffer.write(b);
    }

    private final class TeeServletOutputStream extends ServletOutputStream {

        private final ServletOutputStream delegate;

        private TeeServletOutputStream(ServletOutputStream delegate) {
            this.delegate = delegate;
        }

        @Override
        public boolean isReady() {
            return delegate.isReady();
        }

        @Override
        public void setWriteListener(WriteListener writeListener) {
            delegate.setWriteListener(writeListener);
        }

        @Override
        public void write(int b) throws IOException {
            captureSingleByte(b);
            delegate.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            captureBytes(b, off, len);
            delegate.write(b, off, len);
        }

        @Override
        public void flush() throws IOException {
            delegate.flush();
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }
}
