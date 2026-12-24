package com.chaos.storage;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;

/**
 * 统计已读取字节数的输入流，供存储实现在大小未知的上传后给出实际字节数。
 *
 * <p>不支持 {@code mark/reset}：厂商 SDK 重试时回退流会让计数失真，因此直接声明不支持。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public final class CountingInputStream extends FilterInputStream {

    private long count;

    /**
     * 包装输入流。
     *
     * @param in 被统计的输入流
     */
    public CountingInputStream(InputStream in) {
        super(Objects.requireNonNull(in, "inputStream must not be null"));
    }

    /**
     * 已读取（含跳过）的字节数。
     *
     * @return 字节数
     */
    public long count() {
        return count;
    }

    @Override
    public int read() throws IOException {
        int value = in.read();
        if (value >= 0) {
            count++;
        }
        return value;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        int size = in.read(buffer, offset, length);
        if (size > 0) {
            count += size;
        }
        return size;
    }

    @Override
    public long skip(long n) throws IOException {
        long skipped = in.skip(n);
        if (skipped > 0) {
            count += skipped;
        }
        return skipped;
    }

    @Override
    public boolean markSupported() {
        return false;
    }

    @Override
    public synchronized void mark(int readLimit) {
        // 不支持 mark，见类注释
    }

    @Override
    public synchronized void reset() throws IOException {
        throw new IOException("mark/reset not supported");
    }
}
