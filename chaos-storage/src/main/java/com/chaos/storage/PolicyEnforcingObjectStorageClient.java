package com.chaos.storage;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.io.UncheckedIOException;
import java.net.URL;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 按 {@link StoragePolicy} 校验上传的对象存储装饰器。
 *
 * <p>大小已知时直接比较；大小未知（{@code size < 0}）时包装输入流，读取超过上限立即中断上传，
 * 防止客户端通过分块上传绕过大小限制。内容类型除了看声明值，还会读取文件头做魔数嗅探
 * （{@link StoragePolicy#allowsContent}），声明与内容不符时拒绝。</p>
 *
 * <p>其余写入口同样受策略约束：复制按源对象记录的类型和目标 key 校验；分片上传在开始时校验声明类型、
 * 每片校验大小，合并后复核总大小和文件头，不通过则删除已合并的对象；预签名 PUT 直传无法在上传时校验内容，
 * 只有策略显式允许（{@link StoragePolicy#allowPresignedPut()}）才签发。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class PolicyEnforcingObjectStorageClient implements ObjectStorageClient {

    private final ObjectStorageClient delegate;

    private final StoragePolicy policy;

    /**
     * 创建策略装饰器。
     */
    public PolicyEnforcingObjectStorageClient(ObjectStorageClient delegate, StoragePolicy policy) {
        this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
        this.policy = policy == null ? StoragePolicy.unrestricted() : policy;
    }

    /**
     * 返回被包装的底层对象存储客户端。
     *
     * @return 底层对象存储实现
     */
    public ObjectStorageClient delegate() {
        return delegate;
    }

    /**
     * 返回生效的上传校验策略。
     *
     * @return 上传校验策略
     */
    public StoragePolicy policy() {
        return policy;
    }

    /**
     * 校验 contentType（声明值与文件头）和大小后上传。
     */
    @Override
    public FileObject put(String bucket, String objectKey, InputStream inputStream, long size, String contentType) {
        return delegate.put(bucket, objectKey, checked(objectKey, inputStream, size, contentType), size, contentType);
    }

    /**
     * 校验 contentType（声明值与文件头）和大小后带用户元数据上传。
     */
    @Override
    public FileObject put(String bucket, String objectKey, InputStream inputStream, long size, String contentType,
            Map<String, String> userMetadata) {
        return delegate.put(bucket, objectKey, checked(objectKey, inputStream, size, contentType), size, contentType,
                userMetadata);
    }

    private InputStream checked(String objectKey, InputStream inputStream, long size, String contentType) {
        if (!policy.allowsUpload(contentType, objectKey)) {
            throw new IllegalArgumentException("contentType is not allowed: " + contentType);
        }
        if (policy.limitsSize() && size > policy.maxObjectSize()) {
            throw new IllegalArgumentException("object size exceeds limit " + policy.maxObjectSize() + " bytes");
        }
        InputStream stream = policy.limitsSize()
                ? new LimitedInputStream(inputStream, policy.maxObjectSize())
                : Objects.requireNonNull(inputStream, "inputStream must not be null");
        if (!policy.sniffContentType()) {
            return stream;
        }
        PushbackInputStream probed = new PushbackInputStream(stream, ContentTypeSniffer.PROBE_BYTES);
        byte[] head;
        try {
            head = probed.readNBytes(ContentTypeSniffer.PROBE_BYTES);
            probed.unread(head);
        } catch (IOException ex) {
            IllegalArgumentException sizeLimit = ObjectSizeLimitExceededException.asIllegalArgument(ex);
            if (sizeLimit != null) {
                throw sizeLimit;
            }
            throw new UncheckedIOException("failed to read object content for type detection", ex);
        }
        if (!policy.allowsContent(contentType, objectKey, head, head.length)) {
            throw new IllegalArgumentException("object content does not match an allowed contentType: declared "
                    + contentType + ", detected " + ContentTypeSniffer.sniff(head, head.length));
        }
        return probed;
    }

    @Override
    public InputStream get(String bucket, String objectKey) {
        return delegate.get(bucket, objectKey);
    }

    @Override
    public void delete(String bucket, String objectKey) {
        delegate.delete(bucket, objectKey);
    }

    @Override
    public URL presignedGetUrl(String bucket, String objectKey, Duration ttl) {
        return delegate.presignedGetUrl(bucket, objectKey, ttl);
    }

    @Override
    public ObjectStat stat(String bucket, String objectKey) {
        return delegate.stat(bucket, objectKey);
    }

    @Override
    public boolean exists(String bucket, String objectKey) {
        return delegate.exists(bucket, objectKey);
    }

    @Override
    public ObjectListing list(String bucket, String prefix, String cursor, int limit) {
        return delegate.list(bucket, prefix, cursor, limit);
    }

    /**
     * 按源对象记录的内容类型和目标 key 校验后复制：防止把无类型对象复制成 {@code .html} 这类会被存储按扩展名推断类型的 key。
     */
    @Override
    public FileObject copy(String sourceBucket, String sourceKey, String targetBucket, String targetKey) {
        ObjectStat source = delegate.stat(sourceBucket, sourceKey);
        if (!policy.allowsUpload(source.contentType(), targetKey)) {
            throw new IllegalArgumentException("contentType is not allowed: " + source.contentType());
        }
        if (policy.limitsSize() && source.size() > policy.maxObjectSize()) {
            throw new IllegalArgumentException("object size exceeds limit " + policy.maxObjectSize() + " bytes");
        }
        return delegate.copy(sourceBucket, sourceKey, targetBucket, targetKey);
    }

    /**
     * 策略允许直传且声明类型在白名单内时才签发预签名 PUT 地址。
     *
     * @throws IllegalArgumentException 策略不允许直传，或声明类型不被允许
     */
    @Override
    public URL presignedPutUrl(String bucket, String objectKey, Duration ttl, String contentType) {
        if (!policy.allowPresignedPut()) {
            throw new IllegalArgumentException("presigned PUT upload is disabled by storage policy "
                    + "(chaos.storage.presigned-put-enabled=false): direct uploads bypass size and content checks");
        }
        if (!policy.allowsUpload(contentType, objectKey)) {
            throw new IllegalArgumentException("contentType is not allowed: " + contentType);
        }
        return delegate.presignedPutUrl(bucket, objectKey, ttl, contentType);
    }

    @Override
    public String initiateMultipartUpload(String bucket, String objectKey, String contentType) {
        if (!policy.allowsUpload(contentType, objectKey)) {
            throw new IllegalArgumentException("contentType is not allowed: " + contentType);
        }
        return delegate.initiateMultipartUpload(bucket, objectKey, contentType);
    }

    @Override
    public UploadedPart uploadPart(String bucket, String objectKey, String uploadId, int partNumber,
            InputStream inputStream, long size) {
        if (policy.limitsSize() && size > policy.maxObjectSize()) {
            throw new IllegalArgumentException("object size exceeds limit " + policy.maxObjectSize() + " bytes");
        }
        InputStream stream = policy.limitsSize()
                ? new LimitedInputStream(inputStream, policy.maxObjectSize())
                : inputStream;
        return delegate.uploadPart(bucket, objectKey, uploadId, partNumber, stream, size);
    }

    /**
     * 合并分片后复核总大小与文件头；不通过时删除已合并的对象并抛出 {@link IllegalArgumentException}。
     */
    @Override
    public FileObject completeMultipartUpload(String bucket, String objectKey, String uploadId,
            List<UploadedPart> parts) {
        if (policy.limitsSize() && parts != null) {
            long declared = parts.stream().filter(Objects::nonNull).mapToLong(part -> Math.max(part.size(), 0)).sum();
            if (declared > policy.maxObjectSize()) {
                delegate.abortMultipartUpload(bucket, objectKey, uploadId);
                throw new IllegalArgumentException("object size exceeds limit " + policy.maxObjectSize() + " bytes");
            }
        }
        FileObject completed = delegate.completeMultipartUpload(bucket, objectKey, uploadId, parts);
        String violation = violationAfterMultipart(completed);
        if (violation != null) {
            delegate.delete(bucket, objectKey);
            throw new IllegalArgumentException(violation);
        }
        return completed;
    }

    private String violationAfterMultipart(FileObject completed) {
        if (policy.limitsSize() && completed.size() > policy.maxObjectSize()) {
            return "object size exceeds limit " + policy.maxObjectSize() + " bytes";
        }
        if (!policy.sniffContentType()) {
            return null;
        }
        byte[] head;
        try (InputStream content = delegate.get(completed.bucket(), completed.objectKey())) {
            head = content.readNBytes(ContentTypeSniffer.PROBE_BYTES);
        } catch (IOException ex) {
            throw new UncheckedIOException("failed to read object content for type detection", ex);
        }
        if (policy.allowsContent(completed.contentType(), completed.objectKey(), head, head.length)) {
            return null;
        }
        return "object content does not match an allowed contentType: declared " + completed.contentType()
                + ", detected " + ContentTypeSniffer.sniff(head, head.length);
    }

    @Override
    public void abortMultipartUpload(String bucket, String objectKey, String uploadId) {
        delegate.abortMultipartUpload(bucket, objectKey, uploadId);
    }

    /**
     * 读取超过上限时抛出 IOException 的输入流。
     */
    static final class LimitedInputStream extends FilterInputStream {

        private final long limit;

        private long read;

        LimitedInputStream(InputStream in, long limit) {
            super(Objects.requireNonNull(in, "inputStream must not be null"));
            this.limit = limit;
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            if (value >= 0) {
                count(1);
            }
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int n = super.read(buffer, offset, length);
            if (n > 0) {
                count(n);
            }
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            long skipped = super.skip(n);
            if (skipped > 0) {
                count(skipped);
            }
            return skipped;
        }

        private void count(long n) throws IOException {
            read += n;
            if (read > limit) {
                throw new ObjectSizeLimitExceededException(limit);
            }
        }
    }
}
