package com.chaos.storage.minio;

import com.chaos.storage.FileObject;
import com.chaos.storage.ObjectStorageArguments;
import com.chaos.storage.ObjectStorageClient;
import io.minio.GetObjectArgs;
import io.minio.GetPresignedObjectUrlArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.StatObjectArgs;
import io.minio.http.Method;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * MinIO 对象存储客户端实现。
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
        ObjectStorageArguments.requireBucket(bucket);
        ObjectStorageArguments.requireObjectKey(objectKey);
        long objectSize = size < 0 ? -1 : size;
        long partSize = objectSize < 0 ? UNKNOWN_SIZE_PART_SIZE : -1;
        try {
            minioClient.putObject(PutObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    .stream(inputStream, objectSize, partSize)
                    .contentType(contentType)
                    .build());
            return new FileObject(bucket, objectKey, contentType, objectSize, Instant.now());
        } catch (Exception ex) {
            throw new IllegalStateException("MinIO put object failed: " + objectKey, ex);
        }
    }

    /**
     * 从 MinIO 打开对象流。
     */
    @Override
    public InputStream get(String bucket, String objectKey) {
        ObjectStorageArguments.requireBucket(bucket);
        ObjectStorageArguments.requireObjectKey(objectKey);
        try {
            return minioClient.getObject(GetObjectArgs.builder().bucket(bucket).object(objectKey).build());
        } catch (Exception ex) {
            throw new IllegalStateException("MinIO get object failed: " + objectKey, ex);
        }
    }

    /**
     * 从 MinIO 删除对象。
     */
    @Override
    public void delete(String bucket, String objectKey) {
        ObjectStorageArguments.requireBucket(bucket);
        ObjectStorageArguments.requireObjectKey(objectKey);
        try {
            minioClient.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(objectKey).build());
        } catch (Exception ex) {
            throw new IllegalStateException("MinIO delete object failed: " + objectKey, ex);
        }
    }

    /**
     * 创建 MinIO 预签名 GET URL。
     */
    @Override
    public URL presignedGetUrl(String bucket, String objectKey, Duration ttl) {
        ObjectStorageArguments.requireBucket(bucket);
        ObjectStorageArguments.requireObjectKey(objectKey);
        ObjectStorageArguments.requirePresignedTtl(ttl);
        try {
            GetPresignedObjectUrlArgs.Builder args = GetPresignedObjectUrlArgs.builder()
                    .method(Method.GET)
                    .bucket(bucket)
                    .object(objectKey)
                    .expiry(Math.toIntExact(ttl.toSeconds()));
            if (presignedAttachment) {
                args.extraQueryParams(Map.of("response-content-disposition", "attachment"));
            }
            String url = minioClient.getPresignedObjectUrl(args.build());
            return URI.create(url).toURL();
        } catch (MalformedURLException | IllegalArgumentException ex) {
            throw new IllegalStateException("Invalid MinIO presigned URL: " + objectKey, ex);
        } catch (Exception ex) {
            throw new IllegalStateException("MinIO presigned URL failed: " + objectKey, ex);
        }
    }

    /**
     * 查询对象元数据。
     */
    public FileObject stat(String bucket, String objectKey) {
        ObjectStorageArguments.requireBucket(bucket);
        ObjectStorageArguments.requireObjectKey(objectKey);
        try {
            var stat = minioClient.statObject(StatObjectArgs.builder().bucket(bucket).object(objectKey).build());
            return new FileObject(bucket, objectKey, stat.contentType(), stat.size(), stat.lastModified().toInstant());
        } catch (Exception ex) {
            throw new IllegalStateException("MinIO stat object failed: " + objectKey, ex);
        }
    }
}
