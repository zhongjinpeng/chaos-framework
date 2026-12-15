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
import java.util.function.BooleanSupplier;

/**
 * 带内存上限与流式媒体类型熔断保护的 HTTP 响应包装器。
 *
 * <p>与无界扩容的 {@code ContentCachingResponseWrapper} 不同：</p>
 * <ul>
 *     <li>所有输出字节直接写往底层响应输出流，不再把完整响应攒在堆内存里等过滤器结束再拷贝；</li>
 *     <li>当响应 {@code Content-Type} 属于二进制下载流（{@code application/octet-stream}、
 *     {@code application/vnd.openxmlformats*}）或服务端事件流（{@code text/event-stream}）时，立即关闭并释放堆缓冲；</li>
 *     <li>当累计写出字节数超过 {@code maxBodySize} 时，立即停止堆内存拷贝并释放已分配缓冲，彻底消除大文件 POST 导出 OOM 风险；</li>
 *     <li>是否采集在首次写出时按 {@code captureEnabled} 决定一次：非幂等接口的响应不分配缓冲、不拷贝。</li>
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

    /**
     * 本次响应不需要采集（例如没有标注 {@code @Idempotent} 的接口）。
     */
    private boolean disabled;

    private ServletOutputStream teeOutputStream;

    private PrintWriter writer;

    private final BooleanSupplier captureEnabled;

    /**
     * 是否已在首次写出时决定采集与否。
     */
    private boolean captureDecided;

    BoundedBodyCaptureResponseWrapper(HttpServletResponse response, long maxBodySize) {
        this(response, maxBodySize, () -> true);
    }

    BoundedBodyCaptureResponseWrapper(HttpServletResponse response, long maxBodySize, BooleanSupplier captureEnabled) {
        super(response);
        this.maxBodySize = Math.max(0L, maxBodySize);
        this.captureEnabled = captureEnabled == null ? () -> true : captureEnabled;
        this.streaming = isStreamingContentType(response.getContentType());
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
        this.captureBuffer = null;
        this.captureDecided = false;
        this.disabled = false;
    }

    /**
     * 首次写出时决定是否采集：未开启采集的响应直接视为不保存，不分配缓冲。
     */
    private void decideCapture() {
        if (captureDecided) {
            return;
        }
        captureDecided = true;
        // 媒体类型由 setContentType/setHeader 实时跟踪，这里只在首次写出时兜底检查一次，不再逐次写出做字符串匹配
        if (!streaming && isStreamingContentType(getContentType())) {
            markStreaming();
        }
        if (streaming || !captureEnabled.getAsBoolean() || maxBodySize <= 0) {
            captureBuffer = null;
            disabled = true;
            return;
        }
        captureBuffer = new ByteArrayOutputStream((int) Math.min(1024L, maxBodySize));
    }

    private void captureBytes(byte[] bytes, int off, int len) {
        if (len <= 0) {
            return;
        }
        totalWrittenBytes += len;
        decideCapture();
        if (streaming || overflowed || disabled) {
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
        decideCapture();
        if (streaming || overflowed || disabled) {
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
