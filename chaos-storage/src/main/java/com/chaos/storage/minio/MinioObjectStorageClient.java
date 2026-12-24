package com.chaos.storage.minio;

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
import io.minio.ComposeObjectArgs;
import io.minio.ComposeSource;
import io.minio.CopyObjectArgs;
import io.minio.CopySource;
import io.minio.GetObjectArgs;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.ListObjectsArgs;
import io.minio.MinioClient;
import io.minio.ObjectWriteResponse;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.Result;
import io.minio.StatObjectArgs;
import io.minio.StatObjectResponse;
import io.minio.errors.ErrorResponseException;
import io.minio.errors.ServerException;
import io.minio.http.Method;
import io.minio.messages.Item;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * MinIO 对象存储客户端实现。
 *
 * <p>分片上传只使用 {@link MinioClient} 的公开接口：每个分片先存为保留前缀 {@value #MULTIPART_PREFIX} 下的临时对象，
 * 完成时用服务端 {@code composeObject} 合并（数据不经过应用内存），随后删除临时对象。保留前缀下的对象不会出现在
 * {@link #list} 的结果里；放弃的上传需要调用 {@link #abortMultipartUpload}，或给该前缀配置生命周期规则兜底清理。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class MinioObjectStorageClient implements ObjectStorageClient {

    /**
     * 未知大小时的分块大小（10 MiB）。MinIO 要求 size 未知时必须指定 5 MiB ~ 5 GiB 的 partSize，
     * 否则直接抛异常。
     */
    static final long UNKNOWN_SIZE_PART_SIZE = 10L * 1024 * 1024;

    /**
     * 分片上传临时对象使用的保留前缀。
     */
    static final String MULTIPART_PREFIX = ".chaos-multipart/";

    private static final String MANIFEST = "manifest";

    private static final String MANIFEST_KEY_METADATA = "chaos-object-key";

    private static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";

    private static final Set<String> NOT_FOUND_CODES = Set.of(
            "NoSuchKey", "NoSuchBucket", "NoSuchUpload", "NoSuchVersion", "NoSuchObject", "ResourceNotFound");

    private static final Set<String> ACCESS_DENIED_CODES = Set.of(
            "AccessDenied", "InvalidAccessKeyId", "SignatureDoesNotMatch", "AllAccessDisabled", "AccountProblem",
            "ExpiredToken", "InvalidToken", "TokenRefreshRequired");

    private static final Set<String> INVALID_ARGUMENT_CODES = Set.of(
            "InvalidArgument", "InvalidPart", "InvalidPartOrder", "EntityTooSmall", "EntityTooLarge",
            "InvalidBucketName", "InvalidObjectName", "KeyTooLongError", "MalformedXML", "InvalidRequest",
            "InvalidRange", "MetadataTooLarge", "XMinioInvalidObjectName");

    private static final Set<String> UNAVAILABLE_CODES = Set.of(
            "SlowDown", "ServiceUnavailable", "InternalError", "RequestTimeout", "RequestTimeTooSkewed",
            "OperationAborted", "XMinioServerNotInitialized", "RetryHead");

    private final MinioClient minioClient;

    private final boolean presignedAttachment;

    /**
     * 创建 MinIO 对象存储客户端；预签名下载地址强制以附件方式下载。
     */
    public MinioObjectStorageClient(MinioClient minioClient) {
        this(minioClient, true);
    }

    /**
     * 创建 MinIO 对象存储客户端。
     *
     * @param minioClient MinIO 客户端
     * @param presignedAttachment 预签名 GET 地址是否附带 {@code response-content-disposition=attachment}，
     *                            让浏览器下载而不是在存储域名下直接渲染（防止上传的 HTML/SVG 形成存储型 XSS）
     */
    public MinioObjectStorageClient(MinioClient minioClient, boolean presignedAttachment) {
        this.minioClient = minioClient;
        this.presignedAttachment = presignedAttachment;
    }

    /**
     * 上传对象到 MinIO。
     */
    @Override
    public FileObject put(String bucket, String objectKey, InputStream inputStream, long size, String contentType) {
        return put(bucket, objectKey, inputStream, size, contentType, Map.of());
    }

    /**
     * 上传对象到 MinIO 并保存用户元数据（{@code x-amz-meta-*}）。
     */
    @Override
    public FileObject put(String bucket, String objectKey, InputStream inputStream, long size, String contentType,
            Map<String, String> userMetadata) {
        ObjectStorageArguments.requireBucket(bucket);
        requireUserObjectKey(objectKey);
        Map<String, String> metadata = ObjectStorageArguments.requireUserMetadata(userMetadata);
        try {
            long written = putObject(bucket, objectKey, inputStream, size, contentType, metadata).written();
            return new FileObject(bucket, objectKey, contentType, written, Instant.now());
        } catch (Exception ex) {
            throw translate("put object", bucket, objectKey, ex);
        }
    }

    /**
     * 从 MinIO 打开对象流。
     */
    @Override
    public InputStream get(String bucket, String objectKey) {
        ObjectStorageArguments.requireBucket(bucket);
        requireUserObjectKey(objectKey);
        try {
            return minioClient.getObject(GetObjectArgs.builder().bucket(bucket).object(objectKey).build());
        } catch (Exception ex) {
            throw translate("get object", bucket, objectKey, ex);
        }
    }

    /**
     * 从 MinIO 删除对象。
     */
    @Override
    public void delete(String bucket, String objectKey) {
        ObjectStorageArguments.requireBucket(bucket);
        requireUserObjectKey(objectKey);
        try {
            remove(bucket, objectKey);
        } catch (Exception ex) {
            throw translate("delete object", bucket, objectKey, ex);
        }
    }

    /**
     * 创建 MinIO 预签名 GET URL。
     */
    @Override
    public URL presignedGetUrl(String bucket, String objectKey, Duration ttl) {
        ObjectStorageArguments.requireBucket(bucket);
        requireUserObjectKey(objectKey);
        ObjectStorageArguments.requirePresignedTtl(ttl);
        GetPresignedObjectUrlArgs.Builder args = GetPresignedObjectUrlArgs.builder()
                .method(Method.GET)
                .bucket(bucket)
                .object(objectKey)
                .expiry(Math.toIntExact(ttl.toSeconds()));
        if (presignedAttachment) {
            args.extraQueryParams(Map.of("response-content-disposition", "attachment"));
        }
        return presign("presigned GET url", bucket, objectKey, args.build());
    }

    /**
     * 创建 MinIO 预签名 PUT URL。
     *
     * <p>S3 签名 V4 的查询串签名只覆盖 {@code host} 头，内容类型不在签名内：客户端 PUT 时带什么
     * {@code Content-Type}，对象就记录什么类型。上传完成后应调用 {@link #stat} 复核。</p>
     */
    @Override
    public URL presignedPutUrl(String bucket, String objectKey, Duration ttl, String contentType) {
        ObjectStorageArguments.requireBucket(bucket);
        requireUserObjectKey(objectKey);
        ObjectStorageArguments.requirePresignedTtl(ttl);
        return presign("presigned PUT url", bucket, objectKey, GetPresignedObjectUrlArgs.builder()
                .method(Method.PUT)
                .bucket(bucket)
                .object(objectKey)
                .expiry(Math.toIntExact(ttl.toSeconds()))
                .build());
    }

    /**
     * 查询对象元数据。
     *
     * <p>4.4.0 起返回 {@link ObjectStat}（此前返回 {@link FileObject}），并成为端口方法。</p>
     */
    @Override
    public ObjectStat stat(String bucket, String objectKey) {
        ObjectStorageArguments.requireBucket(bucket);
        requireUserObjectKey(objectKey);
        try {
            return toStat(bucket, objectKey, statObject(bucket, objectKey));
        } catch (Exception ex) {
            throw translate("stat object", bucket, objectKey, ex);
        }
    }

    /**
     * 按前缀分页列出对象。列表接口不返回内容类型和用户元数据（需要时对单个对象调用 {@link #stat}）。
     */
    @Override
    public ObjectListing list(String bucket, String prefix, String cursor, int limit) {
        ObjectStorageArguments.requireBucket(bucket);
        String effectivePrefix = ObjectStorageArguments.requirePrefix(prefix);
        ObjectStorageArguments.requireListLimit(limit);
        ListObjectsArgs.Builder args = ListObjectsArgs.builder()
                .bucket(bucket)
                .recursive(true)
                .maxKeys(Math.min(limit + 1, MAX_LIST_LIMIT));
        if (!effectivePrefix.isEmpty()) {
            args.prefix(effectivePrefix);
        }
        if (cursor != null && !cursor.isEmpty()) {
            args.startAfter(cursor);
        }
        try {
            List<ObjectStat> page = new ArrayList<>();
            boolean more = false;
            for (Result<Item> result : minioClient.listObjects(args.build())) {
                Item item = result.get();
                if (item.isDir() || item.objectName().startsWith(MULTIPART_PREFIX)) {
                    continue;
                }
                if (page.size() == limit) {
                    more = true;
                    break;
                }
                page.add(new ObjectStat(bucket, item.objectName(), item.size(), null,
                        item.lastModified() == null ? null : item.lastModified().toInstant(),
                        unquote(item.etag()), Map.of()));
            }
            return new ObjectListing(page, more ? page.get(page.size() - 1).objectKey() : null);
        } catch (Exception ex) {
            RuntimeException translated = translate("list objects", bucket, effectivePrefix, ex);
            if (translated instanceof ObjectStorageException storage && storage.isNotFound()) {
                return new ObjectListing(List.of(), null);
            }
            throw translated;
        }
    }

    /**
     * 服务端复制对象，元数据随对象一起复制。
     */
    @Override
    public FileObject copy(String sourceBucket, String sourceKey, String targetBucket, String targetKey) {
        ObjectStorageArguments.requireBucket(sourceBucket);
        requireUserObjectKey(sourceKey);
        ObjectStorageArguments.requireBucket(targetBucket);
        requireUserObjectKey(targetKey);
        try {
            minioClient.copyObject(CopyObjectArgs.builder()
                    .bucket(targetBucket)
                    .object(targetKey)
                    .source(CopySource.builder().bucket(sourceBucket).object(sourceKey).build())
                    .build());
            StatObjectResponse stat = statObject(targetBucket, targetKey);
            return new FileObject(targetBucket, targetKey, stat.contentType(), stat.size(), Instant.now());
        } catch (Exception ex) {
            throw translate("copy object", sourceBucket, sourceKey, ex);
        }
    }

    @Override
    public String initiateMultipartUpload(String bucket, String objectKey, String contentType) {
        ObjectStorageArguments.requireBucket(bucket);
        requireUserObjectKey(objectKey);
        String uploadId = UUID.randomUUID().toString();
        String manifestContentType = contentType == null || contentType.isBlank() ? DEFAULT_CONTENT_TYPE : contentType;
        try {
            putObject(bucket, MULTIPART_PREFIX + uploadId + "/" + MANIFEST, new ByteArrayInputStream(new byte[0]), 0,
                    manifestContentType, Map.of(MANIFEST_KEY_METADATA, encodeKey(objectKey)));
            return uploadId;
        } catch (Exception ex) {
            throw translate("initiate multipart upload", bucket, objectKey, ex);
        }
    }

    @Override
    public UploadedPart uploadPart(String bucket, String objectKey, String uploadId, int partNumber,
            InputStream inputStream, long size) {
        ObjectStorageArguments.requireBucket(bucket);
        requireUserObjectKey(objectKey);
        ObjectStorageArguments.requireUploadId(uploadId);
        ObjectStorageArguments.requirePartNumber(partNumber);
        try {
            requireUpload(bucket, objectKey, uploadId);
            PutResult result = putObject(bucket, partKey(uploadId, partNumber), inputStream, size,
                    DEFAULT_CONTENT_TYPE, Map.of());
            return new UploadedPart(partNumber, result.etag(), result.written());
        } catch (Exception ex) {
            throw translate("upload part", bucket, objectKey, ex);
        }
    }

    @Override
    public FileObject completeMultipartUpload(String bucket, String objectKey, String uploadId,
            List<UploadedPart> parts) {
        ObjectStorageArguments.requireBucket(bucket);
        requireUserObjectKey(objectKey);
        ObjectStorageArguments.requireUploadId(uploadId);
        List<UploadedPart> sorted = ObjectStorageArguments.requireParts(parts);
        try {
            String contentType = requireUpload(bucket, objectKey, uploadId);
            List<ComposeSource> sources = new ArrayList<>();
            for (UploadedPart part : sorted) {
                sources.add(ComposeSource.builder().bucket(bucket).object(partKey(uploadId, part.partNumber()))
                        .build());
            }
            minioClient.composeObject(ComposeObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    .sources(sources)
                    .headers(Map.of("Content-Type", contentType))
                    .build());
            StatObjectResponse stat = statObject(bucket, objectKey);
            removeUpload(bucket, uploadId);
            return new FileObject(bucket, objectKey, stat.contentType(), stat.size(), Instant.now());
        } catch (Exception ex) {
            RuntimeException translated = translate("complete multipart upload", bucket, objectKey, ex);
            if (translated instanceof ObjectStorageException storage && storage.isNotFound()
                    && !(ex instanceof ObjectStorageException)) {
                // 清单存在但分片对象缺失：调用方给出的分片列表不对。
                throw new ObjectStorageException(Category.INVALID_ARGUMENT, bucket, objectKey,
                        "MinIO multipart upload part has not been uploaded: " + objectKey, ex);
            }
            throw translated;
        }
    }

    @Override
    public void abortMultipartUpload(String bucket, String objectKey, String uploadId) {
        ObjectStorageArguments.requireBucket(bucket);
        requireUserObjectKey(objectKey);
        ObjectStorageArguments.requireUploadId(uploadId);
        try {
            removeUpload(bucket, uploadId);
        } catch (Exception ex) {
            RuntimeException translated = translate("abort multipart upload", bucket, objectKey, ex);
            if (translated instanceof ObjectStorageException storage && storage.isNotFound()) {
                return;
            }
            throw translated;
        }
    }

    private PutResult putObject(String bucket, String objectKey, InputStream inputStream, long size,
            String contentType, Map<String, String> userMetadata) throws Exception {
        long objectSize = size < 0 ? -1 : size;
        long partSize = objectSize < 0 ? UNKNOWN_SIZE_PART_SIZE : -1;
        CountingInputStream counting = new CountingInputStream(inputStream);
        PutObjectArgs.Builder args = PutObjectArgs.builder()
                .bucket(bucket)
                .object(objectKey)
                .stream(counting, objectSize, partSize)
                .contentType(contentType);
        if (!userMetadata.isEmpty()) {
            args.userMetadata(userMetadata);
        }
        ObjectWriteResponse response = minioClient.putObject(args.build());
        return new PutResult(counting.count(), response == null ? null : unquote(response.etag()));
    }

    private StatObjectResponse statObject(String bucket, String objectKey) throws Exception {
        return minioClient.statObject(StatObjectArgs.builder().bucket(bucket).object(objectKey).build());
    }

    private void remove(String bucket, String objectKey) throws Exception {
        minioClient.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(objectKey).build());
    }

    /**
     * 校验分片上传存在且属于该对象，返回开始上传时声明的内容类型。
     */
    private String requireUpload(String bucket, String objectKey, String uploadId) throws Exception {
        StatObjectResponse manifest;
        try {
            manifest = statObject(bucket, MULTIPART_PREFIX + uploadId + "/" + MANIFEST);
        } catch (ErrorResponseException ex) {
            if (categoryOf(ex) == Category.NOT_FOUND) {
                throw uploadNotFound(bucket, objectKey, uploadId, ex);
            }
            throw ex;
        }
        Map<String, String> metadata = manifest.userMetadata();
        String owner = null;
        if (metadata != null) {
            for (Map.Entry<String, String> entry : metadata.entrySet()) {
                if (MANIFEST_KEY_METADATA.equalsIgnoreCase(entry.getKey())) {
                    owner = entry.getValue();
                }
            }
        }
        if (!encodeKey(objectKey).equals(owner)) {
            throw uploadNotFound(bucket, objectKey, uploadId, null);
        }
        return manifest.contentType() == null ? DEFAULT_CONTENT_TYPE : manifest.contentType();
    }

    private static ObjectStorageException uploadNotFound(String bucket, String objectKey, String uploadId,
            Throwable cause) {
        return new ObjectStorageException(Category.NOT_FOUND, bucket, objectKey,
                "multipart upload not found: " + uploadId, cause);
    }

    private void removeUpload(String bucket, String uploadId) throws Exception {
        String prefix = MULTIPART_PREFIX + uploadId + "/";
        List<String> keys = new ArrayList<>();
        for (Result<Item> result : minioClient.listObjects(
                ListObjectsArgs.builder().bucket(bucket).prefix(prefix).recursive(true).build())) {
            Item item = result.get();
            if (!item.isDir()) {
                keys.add(item.objectName());
            }
        }
        for (String key : keys) {
            remove(bucket, key);
        }
    }

    private URL presign(String operation, String bucket, String objectKey, GetPresignedObjectUrlArgs args) {
        try {
            return URI.create(minioClient.getPresignedObjectUrl(args)).toURL();
        } catch (java.net.MalformedURLException | IllegalArgumentException ex) {
            throw new ObjectStorageException(Category.UNKNOWN, bucket, objectKey,
                    "Invalid MinIO presigned URL: " + objectKey, ex);
        } catch (Exception ex) {
            throw translate(operation, bucket, objectKey, ex);
        }
    }

    private static ObjectStat toStat(String bucket, String objectKey, StatObjectResponse stat) {
        Map<String, String> userMetadata = new LinkedHashMap<>();
        if (stat.userMetadata() != null) {
            stat.userMetadata().forEach((name, value) -> userMetadata.put(name.toLowerCase(Locale.ROOT), value));
        }
        return new ObjectStat(bucket, objectKey, stat.size(), stat.contentType(),
                stat.lastModified() == null ? null : stat.lastModified().toInstant(), unquote(stat.etag()),
                userMetadata);
    }

    private static String partKey(String uploadId, int partNumber) {
        return MULTIPART_PREFIX + uploadId + "/" + String.format("part-%05d", partNumber);
    }

    private static String encodeKey(String objectKey) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(objectKey.getBytes(StandardCharsets.UTF_8));
    }

    private static String unquote(String etag) {
        if (etag == null) {
            return null;
        }
        return etag.length() >= 2 && etag.startsWith("\"") && etag.endsWith("\"")
                ? etag.substring(1, etag.length() - 1)
                : etag;
    }

    /**
     * 业务对象不能落在分片上传的保留前缀下。
     */
    private static void requireUserObjectKey(String objectKey) {
        ObjectStorageArguments.requireObjectKey(objectKey);
        if (objectKey.startsWith(MULTIPART_PREFIX)) {
            throw new IllegalArgumentException("objectKey must not start with reserved prefix " + MULTIPART_PREFIX);
        }
    }

    private static Category categoryOf(ErrorResponseException ex) {
        String code = ex.errorResponse() == null ? null : ex.errorResponse().code();
        if (code == null) {
            return Category.UNKNOWN;
        }
        if (NOT_FOUND_CODES.contains(code)) {
            return Category.NOT_FOUND;
        }
        if (ACCESS_DENIED_CODES.contains(code)) {
            return Category.ACCESS_DENIED;
        }
        if (INVALID_ARGUMENT_CODES.contains(code)) {
            return Category.INVALID_ARGUMENT;
        }
        return UNAVAILABLE_CODES.contains(code) ? Category.UNAVAILABLE : Category.UNKNOWN;
    }

    private static RuntimeException translate(String operation, String bucket, String objectKey, Exception failure) {
        if (failure instanceof ObjectStorageException storage) {
            return storage;
        }
        IllegalArgumentException sizeLimit = ObjectSizeLimitExceededException.asIllegalArgument(failure);
        if (sizeLimit != null) {
            return sizeLimit;
        }
        Category category;
        if (failure instanceof ErrorResponseException response) {
            category = categoryOf(response);
        } else if (failure instanceof IOException || failure instanceof ServerException) {
            category = Category.UNAVAILABLE;
        } else if (failure instanceof IllegalArgumentException) {
            category = Category.INVALID_ARGUMENT;
        } else {
            category = Category.UNKNOWN;
        }
        return new ObjectStorageException(category, bucket, objectKey,
                "MinIO " + operation + " failed: " + objectKey, failure);
    }

    private record PutResult(long written, String etag) {
    }
}
