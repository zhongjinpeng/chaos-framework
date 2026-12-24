package com.chaos.storage.oss;

import com.aliyun.oss.ClientException;
import com.aliyun.oss.HttpMethod;
import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSException;
import com.aliyun.oss.model.AbortMultipartUploadRequest;
import com.aliyun.oss.model.CompleteMultipartUploadRequest;
import com.aliyun.oss.model.GeneratePresignedUrlRequest;
import com.aliyun.oss.model.InitiateMultipartUploadRequest;
import com.aliyun.oss.model.ListObjectsRequest;
import com.aliyun.oss.model.OSSObjectSummary;
import com.aliyun.oss.model.ObjectMetadata;
import com.aliyun.oss.model.PartETag;
import com.aliyun.oss.model.ResponseHeaderOverrides;
import com.aliyun.oss.model.UploadPartRequest;
import com.aliyun.oss.model.UploadPartResult;
import com.chaos.storage.CountingInputStream;
import com.chaos.storage.FileObject;
import com.chaos.storage.ObjectListing;
import com.chaos.storage.ObjectSizeLimitExceededException;
import com.chaos.storage.ObjectStat;
import com.chaos.storage.ObjectStorageArguments;
import com.chaos.storage.ObjectStorageClient;
import com.chaos.storage.ObjectStorageException;
import com.chaos.storage.ObjectStorageException.Category;
import com.chaos.storage.UploadedPart;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 阿里云 OSS 对象存储客户端实现。
 *
 * @author Michael
 * @since 1.0.0
 */
public class OssObjectStorageClient implements ObjectStorageClient {

    private static final Set<String> NOT_FOUND_CODES = Set.of(
            "NoSuchKey", "NoSuchBucket", "NoSuchUpload", "NoSuchVersion", "SymlinkTargetNotExist");

    private static final Set<String> ACCESS_DENIED_CODES = Set.of(
            "AccessDenied", "InvalidAccessKeyId", "SignatureDoesNotMatch", "SecurityTokenExpired",
            "InvalidSecurityToken", "UserDisable");

    private static final Set<String> INVALID_ARGUMENT_CODES = Set.of(
            "InvalidArgument", "InvalidPart", "InvalidPartOrder", "EntityTooSmall", "EntityTooLarge",
            "InvalidBucketName", "InvalidObjectName", "InvalidTargetBucketForLogging", "MalformedXML",
            "FilePartNotExist", "FilePartStale", "InvalidDigest", "MissingContentLength", "MissingArgument");

    private static final Set<String> UNAVAILABLE_CODES = Set.of(
            "InternalError", "RequestTimeout", "RequestTimeTooSkewed", "ServiceUnavailable", "SlowDown",
            "DownloadTrafficRateLimitExceeded", "UploadTrafficRateLimitExceeded", "QpsLimitExceeded");

    private final OSS oss;

    private final boolean presignedAttachment;

    /**
     * 创建 OSS 对象存储客户端；预签名下载地址强制以附件方式下载。
     */
    public OssObjectStorageClient(OSS oss) {
        this(oss, true);
    }

    /**
     * 创建 OSS 对象存储客户端。
     *
     * @param oss OSS 客户端
     * @param presignedAttachment 预签名 GET 地址是否覆盖响应头 {@code Content-Disposition: attachment}，
     *                            让浏览器下载而不是在存储域名下直接渲染（防止上传的 HTML/SVG 形成存储型 XSS）
     */
    public OssObjectStorageClient(OSS oss, boolean presignedAttachment) {
        this.oss = oss;
        this.presignedAttachment = presignedAttachment;
    }

    /**
     * 上传对象到 OSS。
     */
    @Override
    public FileObject put(String bucket, String objectKey, InputStream inputStream, long size, String contentType) {
        return put(bucket, objectKey, inputStream, size, contentType, Map.of());
    }

    /**
     * 上传对象到 OSS 并保存用户元数据（{@code x-oss-meta-*}）。
     */
    @Override
    public FileObject put(String bucket, String objectKey, InputStream inputStream, long size, String contentType,
            Map<String, String> userMetadata) {
        ObjectStorageArguments.requireBucket(bucket);
        ObjectStorageArguments.requireObjectKey(objectKey);
        Map<String, String> userValues = ObjectStorageArguments.requireUserMetadata(userMetadata);
        ObjectMetadata metadata = new ObjectMetadata();
        if (size >= 0) {
            // 大小未知时不设置 Content-Length，由 SDK 使用 chunked 上传；设置 -1 会导致请求失败。
            metadata.setContentLength(size);
        }
        if (contentType != null && !contentType.isBlank()) {
            metadata.setContentType(contentType);
        }
        if (!userValues.isEmpty()) {
            metadata.setUserMetadata(userValues);
        }
        CountingInputStream counting = new CountingInputStream(inputStream);
        call("put object", bucket, objectKey, () -> oss.putObject(bucket, objectKey, counting, metadata));
        return new FileObject(bucket, objectKey, contentType, counting.count(), Instant.now());
    }

    /**
     * 从 OSS 打开对象流。
     */
    @Override
    public InputStream get(String bucket, String objectKey) {
        ObjectStorageArguments.requireBucket(bucket);
        ObjectStorageArguments.requireObjectKey(objectKey);
        return call("get object", bucket, objectKey, () -> oss.getObject(bucket, objectKey).getObjectContent());
    }

    /**
     * 从 OSS 删除对象。
     */
    @Override
    public void delete(String bucket, String objectKey) {
        ObjectStorageArguments.requireBucket(bucket);
        ObjectStorageArguments.requireObjectKey(objectKey);
        call("delete object", bucket, objectKey, () -> oss.deleteObject(bucket, objectKey));
    }

    /**
     * 创建 OSS 预签名 GET URL。
     */
    @Override
    public URL presignedGetUrl(String bucket, String objectKey, Duration ttl) {
        ObjectStorageArguments.requireBucket(bucket);
        ObjectStorageArguments.requireObjectKey(objectKey);
        ObjectStorageArguments.requirePresignedTtl(ttl);
        Date expiration = Date.from(Instant.now().plus(ttl));
        GeneratePresignedUrlRequest request = new GeneratePresignedUrlRequest(bucket, objectKey);
        request.setExpiration(expiration);
        if (presignedAttachment) {
            ResponseHeaderOverrides overrides = new ResponseHeaderOverrides();
            overrides.setContentDisposition("attachment");
            request.setResponseHeaders(overrides);
        }
        return call("presigned GET url", bucket, objectKey, () -> oss.generatePresignedUrl(request));
    }

    /**
     * 创建 OSS 预签名 PUT URL。给出内容类型时它会进入签名，客户端 PUT 必须带完全相同的 {@code Content-Type}。
     */
    @Override
    public URL presignedPutUrl(String bucket, String objectKey, Duration ttl, String contentType) {
        ObjectStorageArguments.requireBucket(bucket);
        ObjectStorageArguments.requireObjectKey(objectKey);
        ObjectStorageArguments.requirePresignedTtl(ttl);
        GeneratePresignedUrlRequest request = new GeneratePresignedUrlRequest(bucket, objectKey, HttpMethod.PUT);
        request.setExpiration(Date.from(Instant.now().plus(ttl)));
        if (contentType != null && !contentType.isBlank()) {
            request.setContentType(contentType);
        }
        return call("presigned PUT url", bucket, objectKey, () -> oss.generatePresignedUrl(request));
    }

    @Override
    public ObjectStat stat(String bucket, String objectKey) {
        ObjectStorageArguments.requireBucket(bucket);
        ObjectStorageArguments.requireObjectKey(objectKey);
        ObjectMetadata metadata = call("stat object", bucket, objectKey,
                () -> oss.getObjectMetadata(bucket, objectKey));
        Map<String, String> userMetadata = new LinkedHashMap<>();
        if (metadata.getUserMetadata() != null) {
            metadata.getUserMetadata().forEach((name, value) -> userMetadata.put(name.toLowerCase(Locale.ROOT), value));
        }
        return new ObjectStat(bucket, objectKey, metadata.getContentLength(), metadata.getContentType(),
                metadata.getLastModified() == null ? null : metadata.getLastModified().toInstant(),
                unquote(metadata.getETag()), userMetadata);
    }

    /**
     * 按前缀分页列出对象。列表接口不返回内容类型和用户元数据（需要时对单个对象调用 {@link #stat}）。
     */
    @Override
    public ObjectListing list(String bucket, String prefix, String cursor, int limit) {
        ObjectStorageArguments.requireBucket(bucket);
        String effectivePrefix = ObjectStorageArguments.requirePrefix(prefix);
        ObjectStorageArguments.requireListLimit(limit);
        ListObjectsRequest request = new ListObjectsRequest(bucket);
        if (!effectivePrefix.isEmpty()) {
            request.setPrefix(effectivePrefix);
        }
        if (cursor != null && !cursor.isEmpty()) {
            request.setMarker(cursor);
        }
        request.setMaxKeys(limit);
        com.aliyun.oss.model.ObjectListing listing;
        try {
            listing = call("list objects", bucket, effectivePrefix, () -> oss.listObjects(request));
        } catch (ObjectStorageException ex) {
            if (ex.isNotFound()) {
                return new ObjectListing(List.of(), null);
            }
            throw ex;
        }
        List<ObjectStat> page = new ArrayList<>();
        for (OSSObjectSummary summary : listing.getObjectSummaries()) {
            page.add(new ObjectStat(bucket, summary.getKey(), summary.getSize(), null,
                    summary.getLastModified() == null ? null : summary.getLastModified().toInstant(),
                    unquote(summary.getETag()), Map.of()));
        }
        String next = null;
        if (listing.isTruncated()) {
            next = listing.getNextMarker() != null ? listing.getNextMarker()
                    : page.isEmpty() ? null : page.get(page.size() - 1).objectKey();
        }
        return new ObjectListing(page, next);
    }

    /**
     * 服务端复制对象，元数据随对象一起复制。
     */
    @Override
    public FileObject copy(String sourceBucket, String sourceKey, String targetBucket, String targetKey) {
        ObjectStorageArguments.requireBucket(sourceBucket);
        ObjectStorageArguments.requireObjectKey(sourceKey);
        ObjectStorageArguments.requireBucket(targetBucket);
        ObjectStorageArguments.requireObjectKey(targetKey);
        call("copy object", sourceBucket, sourceKey,
                () -> oss.copyObject(sourceBucket, sourceKey, targetBucket, targetKey));
        ObjectStat stat = stat(targetBucket, targetKey);
        return new FileObject(targetBucket, targetKey, stat.contentType(), stat.size(), Instant.now());
    }

    @Override
    public String initiateMultipartUpload(String bucket, String objectKey, String contentType) {
        ObjectStorageArguments.requireBucket(bucket);
        ObjectStorageArguments.requireObjectKey(objectKey);
        ObjectMetadata metadata = new ObjectMetadata();
        if (contentType != null && !contentType.isBlank()) {
            metadata.setContentType(contentType);
        }
        return call("initiate multipart upload", bucket, objectKey,
                () -> oss.initiateMultipartUpload(new InitiateMultipartUploadRequest(bucket, objectKey, metadata))
                        .getUploadId());
    }

    @Override
    public UploadedPart uploadPart(String bucket, String objectKey, String uploadId, int partNumber,
            InputStream inputStream, long size) {
        ObjectStorageArguments.requireBucket(bucket);
        ObjectStorageArguments.requireObjectKey(objectKey);
        ObjectStorageArguments.requireUploadId(uploadId);
        ObjectStorageArguments.requirePartNumber(partNumber);
        InputStream content = inputStream;
        long partSize = size;
        if (size < 0) {
            // OSS 上传分片必须给出大小，未知时先缓冲整片。
            byte[] buffered;
            try {
                buffered = inputStream.readAllBytes();
            } catch (IOException ex) {
                throw translate("upload part", bucket, objectKey, ex);
            }
            content = new ByteArrayInputStream(buffered);
            partSize = buffered.length;
        }
        UploadPartRequest request = new UploadPartRequest(bucket, objectKey, uploadId, partNumber, content, partSize);
        long uploaded = partSize;
        UploadPartResult result = call("upload part", bucket, objectKey, () -> oss.uploadPart(request));
        return new UploadedPart(partNumber, unquote(result.getETag()), uploaded);
    }

    @Override
    public FileObject completeMultipartUpload(String bucket, String objectKey, String uploadId,
            List<UploadedPart> parts) {
        ObjectStorageArguments.requireBucket(bucket);
        ObjectStorageArguments.requireObjectKey(objectKey);
        ObjectStorageArguments.requireUploadId(uploadId);
        List<PartETag> tags = ObjectStorageArguments.requireParts(parts).stream()
                .map(part -> new PartETag(part.partNumber(), part.etag()))
                .toList();
        call("complete multipart upload", bucket, objectKey, () -> oss.completeMultipartUpload(
                new CompleteMultipartUploadRequest(bucket, objectKey, uploadId, new ArrayList<>(tags))));
        ObjectStat stat = stat(bucket, objectKey);
        return new FileObject(bucket, objectKey, stat.contentType(), stat.size(), Instant.now());
    }

    @Override
    public void abortMultipartUpload(String bucket, String objectKey, String uploadId) {
        ObjectStorageArguments.requireBucket(bucket);
        ObjectStorageArguments.requireObjectKey(objectKey);
        ObjectStorageArguments.requireUploadId(uploadId);
        try {
            call("abort multipart upload", bucket, objectKey,
                    () -> oss.abortMultipartUpload(new AbortMultipartUploadRequest(bucket, objectKey, uploadId)));
        } catch (ObjectStorageException ex) {
            if (!ex.isNotFound()) {
                throw ex;
            }
        }
    }

    private static <T> T call(String operation, String bucket, String objectKey, Supplier<T> action) {
        try {
            return action.get();
        } catch (OSSException | ClientException ex) {
            throw translate(operation, bucket, objectKey, ex);
        }
    }

    private static RuntimeException translate(String operation, String bucket, String objectKey, Exception failure) {
        IllegalArgumentException sizeLimit = ObjectSizeLimitExceededException.asIllegalArgument(failure);
        if (sizeLimit != null) {
            return sizeLimit;
        }
        Category category;
        if (failure instanceof OSSException service) {
            String code = service.getErrorCode();
            if (code == null) {
                category = Category.UNKNOWN;
            } else if (NOT_FOUND_CODES.contains(code)) {
                category = Category.NOT_FOUND;
            } else if (ACCESS_DENIED_CODES.contains(code)) {
                category = Category.ACCESS_DENIED;
            } else if (INVALID_ARGUMENT_CODES.contains(code)) {
                category = Category.INVALID_ARGUMENT;
            } else {
                category = UNAVAILABLE_CODES.contains(code) ? Category.UNAVAILABLE : Category.UNKNOWN;
            }
        } else {
            // ClientException：网络不通、超时、连接池耗尽等客户端侧错误；读取上传内容失败同样视为可重试。
            category = Category.UNAVAILABLE;
        }
        return new ObjectStorageException(category, bucket, objectKey,
                "OSS " + operation + " failed: " + objectKey, failure);
    }

    private static String unquote(String etag) {
        if (etag == null) {
            return null;
        }
        return etag.length() >= 2 && etag.startsWith("\"") && etag.endsWith("\"")
                ? etag.substring(1, etag.length() - 1)
                : etag;
    }
}
