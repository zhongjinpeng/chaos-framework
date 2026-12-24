package com.chaos.storage.local;

import com.chaos.core.digest.Sha256;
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
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 本地卷对象存储适配器：每个 bucket 是可信根目录下的一个子目录，只适用于本地开发或单机验证。
 *
 * <p>宿主必须保证不可信进程不能并发修改该卷。目录布局：</p>
 * <ul>
 *     <li>{@code <root>/<bucket>/<objectKey>}：对象内容；</li>
 *     <li>{@code <root>/.chaos-meta/<bucket>/..}：对象元数据（内容类型、SHA-256、用户元数据），按 objectKey 的摘要命名；</li>
 *     <li>{@code <root>/.chaos-multipart/<uploadId>/}：未完成的分片上传；</li>
 *     <li>{@code <root>/.chaos-tmp/}：写入中的暂存文件。</li>
 * </ul>
 *
 * <p>本地卷没有可公开访问的地址，预签名 GET / PUT 都抛出 {@link UnsupportedOperationException}。
 * 列表每页都会遍历 bucket 目录，不适合大量对象。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class LocalObjectStorageClient implements ObjectStorageClient {

    private static final String META_DIRECTORY = ".chaos-meta";

    private static final String MULTIPART_DIRECTORY = ".chaos-multipart";

    private static final String MANIFEST = "manifest.properties";

    private static final String CONTENT_TYPE = "content-type";

    private static final String SHA256 = "sha256";

    private static final String USER_PREFIX = "user.";

    private static final Pattern BUCKET = Pattern.compile("[A-Za-z0-9_-]{1,128}");

    private final LocalObjectStorage objects;

    /**
     * 创建本地适配器，不发布文件 URL，也不注册 HTTP 端点。
     *
     * @param root 可信本地卷，自身可以是宿主管理的符号链接
     */
    public LocalObjectStorageClient(Path root) {
        objects = new LocalObjectStorage(root, Pattern.compile("[^/]+/.+"));
    }

    @Override
    public FileObject put(
            String bucket, String objectKey, InputStream input, long size, String contentType) {
        return put(bucket, objectKey, input, size, contentType, Map.of());
    }

    @Override
    public FileObject put(String bucket, String objectKey, InputStream input, long size, String contentType,
            Map<String, String> userMetadata) {
        String key = key(bucket, objectKey);
        Map<String, String> metadata = ObjectStorageArguments.requireUserMetadata(userMetadata);
        try {
            var stored = objects.write(key, input);
            writeMeta(bucket, objectKey, contentType, stored.sha256(), metadata);
            return new FileObject(bucket, objectKey, contentType, stored.size(), Instant.now());
        } catch (IOException ex) {
            throw translate("write", bucket, objectKey, ex);
        }
    }

    @Override
    public InputStream get(String bucket, String objectKey) {
        try {
            return LocalObjectStorage.openRegular(objects.resolve(key(bucket, objectKey)));
        } catch (IOException ex) {
            throw translate("open", bucket, objectKey, ex);
        }
    }

    @Override
    public void delete(String bucket, String objectKey) {
        try {
            objects.delete(key(bucket, objectKey));
            Files.deleteIfExists(metaFile(bucket, objectKey));
        } catch (IOException ex) {
            throw translate("delete", bucket, objectKey, ex);
        }
    }

    /**
     * 本地卷没有可公开访问的 URL，下载必须走应用自己的鉴权接口。
     *
     * @param bucket 存储桶
     * @param objectKey 对象 key
     * @param ttl 请求的有效期
     * @return 不会返回
     * @throws UnsupportedOperationException 始终抛出：本地卷无法签名
     */
    @Override
    public URL presignedGetUrl(String bucket, String objectKey, Duration ttl) {
        key(bucket, objectKey);
        ObjectStorageArguments.requirePresignedTtl(ttl);
        throw new UnsupportedOperationException(
                "Local storage requires an authorized download endpoint: stream via ObjectStorageClient#get "
                        + "(or FileTaskService#openResult), or configure chaos.storage.provider=minio/oss");
    }

    /**
     * 本地卷没有可公开访问的 URL，上传必须走应用自己的接口。
     *
     * @throws UnsupportedOperationException 始终抛出：本地卷无法签名
     */
    @Override
    public URL presignedPutUrl(String bucket, String objectKey, Duration ttl, String contentType) {
        key(bucket, objectKey);
        ObjectStorageArguments.requirePresignedTtl(ttl);
        throw new UnsupportedOperationException(
                "Local storage has no public upload URL: upload via ObjectStorageClient#put from an application "
                        + "endpoint, or configure chaos.storage.provider=minio/oss");
    }

    @Override
    public ObjectStat stat(String bucket, String objectKey) {
        Path file = objects.resolve(key(bucket, objectKey));
        try {
            return statOf(bucket, objectKey, file);
        } catch (IOException ex) {
            throw translate("stat", bucket, objectKey, ex);
        }
    }

    @Override
    public boolean exists(String bucket, String objectKey) {
        return objects.exists(key(bucket, objectKey));
    }

    @Override
    public ObjectListing list(String bucket, String prefix, String cursor, int limit) {
        requireLocalBucket(bucket);
        String effectivePrefix = ObjectStorageArguments.requirePrefix(prefix);
        ObjectStorageArguments.requireListLimit(limit);
        Path bucketDirectory = objects.resolveInternal(bucket);
        if (!Files.isDirectory(bucketDirectory)) {
            return new ObjectListing(List.of(), null);
        }
        try (Stream<Path> files = Files.walk(bucketDirectory)) {
            List<String> keys = files
                    .filter(file -> Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    .filter(file -> !AtomicFileWriter.isTemporary(file))
                    .map(file -> toKey(bucketDirectory, file))
                    .filter(candidate -> candidate.startsWith(effectivePrefix))
                    .filter(candidate -> cursor == null || cursor.isEmpty() || candidate.compareTo(cursor) > 0)
                    .sorted()
                    .limit(limit + 1L)
                    .toList();
            boolean more = keys.size() > limit;
            List<ObjectStat> page = new ArrayList<>();
            for (String candidate : more ? keys.subList(0, limit) : keys) {
                try {
                    page.add(statOf(bucket, candidate, bucketDirectory.resolve(candidate)));
                } catch (NoSuchFileException ignored) {
                    // 遍历后被并发删除
                }
            }
            return new ObjectListing(page, more ? keys.get(limit - 1) : null);
        } catch (IOException | java.io.UncheckedIOException ex) {
            throw translate("list", bucket, effectivePrefix, ex);
        }
    }

    @Override
    public FileObject copy(String sourceBucket, String sourceKey, String targetBucket, String targetKey) {
        Path source = objects.resolve(key(sourceBucket, sourceKey));
        String target = key(targetBucket, targetKey);
        try {
            Properties meta = readMeta(sourceBucket, sourceKey);
            LocalObjectStorage.StoredObject stored;
            try (InputStream content = LocalObjectStorage.openRegular(source)) {
                stored = objects.write(target, content);
            }
            writeMeta(targetBucket, targetKey, meta.getProperty(CONTENT_TYPE), stored.sha256(), userMetadata(meta));
            return new FileObject(targetBucket, targetKey, meta.getProperty(CONTENT_TYPE), stored.size(),
                    Instant.now());
        } catch (IOException ex) {
            throw translate("copy", sourceBucket, sourceKey, ex);
        }
    }

    @Override
    public String initiateMultipartUpload(String bucket, String objectKey, String contentType) {
        key(bucket, objectKey);
        String uploadId = UUID.randomUUID().toString();
        Properties manifest = new Properties();
        manifest.setProperty("bucket", bucket);
        manifest.setProperty("object-key", objectKey);
        if (contentType != null && !contentType.isBlank()) {
            manifest.setProperty(CONTENT_TYPE, contentType);
        }
        try {
            writeProperties(uploadDirectory(uploadId).resolve(MANIFEST), manifest);
            return uploadId;
        } catch (IOException ex) {
            throw translate("initiate multipart upload", bucket, objectKey, ex);
        }
    }

    @Override
    public UploadedPart uploadPart(String bucket, String objectKey, String uploadId, int partNumber,
            InputStream inputStream, long size) {
        key(bucket, objectKey);
        ObjectStorageArguments.requirePartNumber(partNumber);
        try {
            requireUpload(bucket, objectKey, uploadId);
            var stored = objects.writeTo(partFile(uploadId, partNumber), inputStream);
            return new UploadedPart(partNumber, stored.sha256(), stored.size());
        } catch (IOException ex) {
            throw translate("upload part", bucket, objectKey, ex);
        }
    }

    @Override
    public FileObject completeMultipartUpload(String bucket, String objectKey, String uploadId,
            List<UploadedPart> parts) {
        String key = key(bucket, objectKey);
        List<UploadedPart> sorted = ObjectStorageArguments.requireParts(parts);
        try {
            Properties manifest = requireUpload(bucket, objectKey, uploadId);
            List<InputStream> streams = new ArrayList<>();
            try {
                for (UploadedPart part : sorted) {
                    Path file = partFile(uploadId, part.partNumber());
                    if (!Files.isRegularFile(file)) {
                        throw new ObjectStorageException(Category.INVALID_ARGUMENT, bucket, objectKey,
                                "multipart upload part " + part.partNumber() + " has not been uploaded", null);
                    }
                    streams.add(Files.newInputStream(file));
                }
                var stored = objects.write(key, new SequenceInputStream(Collections.enumeration(streams)));
                String contentType = manifest.getProperty(CONTENT_TYPE);
                writeMeta(bucket, objectKey, contentType, stored.sha256(), Map.of());
                deleteRecursively(uploadDirectory(uploadId));
                return new FileObject(bucket, objectKey, contentType, stored.size(), Instant.now());
            } finally {
                for (InputStream stream : streams) {
                    try {
                        stream.close();
                    } catch (IOException ignored) {
                        // 关闭失败不影响结果
                    }
                }
            }
        } catch (IOException ex) {
            throw translate("complete multipart upload", bucket, objectKey, ex);
        }
    }

    @Override
    public void abortMultipartUpload(String bucket, String objectKey, String uploadId) {
        key(bucket, objectKey);
        try {
            deleteRecursively(uploadDirectory(uploadId));
        } catch (IOException ex) {
            throw translate("abort multipart upload", bucket, objectKey, ex);
        }
    }

    /**
     * 清理崩溃残留：超过 {@code olderThan} 未变动的暂存文件，以及超过该时长仍未完成的分片上传。
     *
     * @param olderThan 残留判定时长，必须为正；应明显大于单次上传可能持续的时间
     * @return 删除的暂存文件数与放弃的分片上传数之和
     * @throws ObjectStorageException 遍历存储目录失败
     * @since 4.4.0
     */
    public int purgeStaleUploads(Duration olderThan) {
        try {
            int purged = objects.purgeStaleTemporaryFiles(olderThan);
            Path multipart = objects.resolveInternal(MULTIPART_DIRECTORY);
            if (!Files.isDirectory(multipart)) {
                return purged;
            }
            Instant cutoff = Instant.now().minus(olderThan);
            List<Path> uploads;
            try (Stream<Path> children = Files.list(multipart)) {
                uploads = children.filter(Files::isDirectory).toList();
            }
            for (Path upload : uploads) {
                if (lastActivity(upload).isBefore(cutoff)) {
                    deleteRecursively(upload);
                    purged++;
                }
            }
            return purged;
        } catch (IOException ex) {
            throw translate("purge stale uploads", null, null, ex);
        }
    }

    private static Instant lastActivity(Path upload) throws IOException {
        Instant latest = Files.getLastModifiedTime(upload).toInstant();
        try (Stream<Path> children = Files.list(upload)) {
            for (Path child : children.toList()) {
                Instant modified = Files.getLastModifiedTime(child).toInstant();
                if (modified.isAfter(latest)) {
                    latest = modified;
                }
            }
        } catch (NoSuchFileException ignored) {
            // 并发完成或放弃
        }
        return latest;
    }

    private ObjectStat statOf(String bucket, String objectKey, Path file) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
        if (!attributes.isRegularFile()) {
            throw new NoSuchFileException(file.toString());
        }
        Properties meta = readMeta(bucket, objectKey);
        return new ObjectStat(bucket, objectKey, attributes.size(), meta.getProperty(CONTENT_TYPE),
                attributes.lastModifiedTime().toInstant(), meta.getProperty(SHA256), userMetadata(meta));
    }

    private Properties requireUpload(String bucket, String objectKey, String uploadId) throws IOException {
        Path manifestFile = uploadDirectory(uploadId).resolve(MANIFEST);
        if (!Files.isRegularFile(manifestFile)) {
            throw new ObjectStorageException(Category.NOT_FOUND, bucket, objectKey,
                    "multipart upload not found: " + uploadId, null);
        }
        Properties manifest = readProperties(manifestFile);
        if (!bucket.equals(manifest.getProperty("bucket")) || !objectKey.equals(manifest.getProperty("object-key"))) {
            throw new ObjectStorageException(Category.NOT_FOUND, bucket, objectKey,
                    "multipart upload not found: " + uploadId, null);
        }
        return manifest;
    }

    private Path uploadDirectory(String uploadId) {
        return objects.resolveInternal(MULTIPART_DIRECTORY + "/" + ObjectStorageArguments.requireUploadId(uploadId));
    }

    private Path partFile(String uploadId, int partNumber) {
        return uploadDirectory(uploadId).resolve(String.format("part-%05d", partNumber));
    }

    private Path metaFile(String bucket, String objectKey) {
        String digest = Sha256.hex(objectKey);
        return objects.resolveInternal(
                META_DIRECTORY + "/" + bucket + "/" + digest.substring(0, 2) + "/" + digest + ".properties");
    }

    private void writeMeta(String bucket, String objectKey, String contentType, String sha256,
            Map<String, String> userMetadata) throws IOException {
        Properties meta = new Properties();
        if (contentType != null && !contentType.isBlank()) {
            meta.setProperty(CONTENT_TYPE, contentType);
        }
        if (sha256 != null) {
            meta.setProperty(SHA256, sha256);
        }
        userMetadata.forEach((name, value) -> meta.setProperty(USER_PREFIX + name, value));
        writeProperties(metaFile(bucket, objectKey), meta);
    }

    private Properties readMeta(String bucket, String objectKey) throws IOException {
        Path file = metaFile(bucket, objectKey);
        return Files.isRegularFile(file) ? readProperties(file) : new Properties();
    }

    private static Map<String, String> userMetadata(Properties meta) {
        Map<String, String> result = new LinkedHashMap<>();
        for (String name : meta.stringPropertyNames()) {
            if (name.startsWith(USER_PREFIX)) {
                result.put(name.substring(USER_PREFIX.length()), meta.getProperty(name));
            }
        }
        return result;
    }

    private void writeProperties(Path file, Properties properties) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (var writer = new java.io.OutputStreamWriter(buffer, StandardCharsets.UTF_8)) {
            properties.store(writer, null);
        }
        AtomicFileWriter.write(file, new ByteArrayInputStream(buffer.toByteArray()),
                objects.root().resolve(LocalObjectStorage.STAGING_DIRECTORY));
    }

    private static Properties readProperties(Path file) throws IOException {
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }

    private static void deleteRecursively(Path directory) throws IOException {
        if (!Files.exists(directory, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Files.walkFileTree(directory, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path visited, IOException failure) throws IOException {
                Files.deleteIfExists(visited);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static String toKey(Path bucketDirectory, Path file) {
        Path relative = bucketDirectory.relativize(file);
        StringBuilder key = new StringBuilder();
        for (Path segment : relative) {
            if (key.length() > 0) {
                key.append('/');
            }
            key.append(segment);
        }
        return key.toString();
    }

    private static RuntimeException translate(String operation, String bucket, String objectKey, Exception failure) {
        IllegalArgumentException sizeLimit = ObjectSizeLimitExceededException.asIllegalArgument(failure);
        if (sizeLimit != null) {
            return sizeLimit;
        }
        Throwable cause = failure instanceof java.io.UncheckedIOException unchecked ? unchecked.getCause() : failure;
        if (cause instanceof NoSuchFileException) {
            return ObjectStorageException.notFound(bucket, objectKey, failure);
        }
        Category category = cause instanceof AccessDeniedException ? Category.ACCESS_DENIED : Category.UNKNOWN;
        return new ObjectStorageException(category, bucket, objectKey,
                "Cannot " + operation + " local object: " + bucket + "/" + objectKey, failure);
    }

    private static void requireLocalBucket(String bucket) {
        ObjectStorageArguments.requireBucket(bucket);
        if (!BUCKET.matcher(bucket).matches()) {
            throw new IllegalArgumentException("Invalid local bucket");
        }
    }

    private static String key(String bucket, String objectKey) {
        requireLocalBucket(bucket);
        return bucket + "/" + ObjectStorageArguments.requireObjectKey(objectKey);
    }
}
