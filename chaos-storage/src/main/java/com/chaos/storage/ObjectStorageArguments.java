package com.chaos.storage;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 对象存储参数校验。
 *
 * <p>所有 {@link ObjectStorageClient} 实现在调用厂商 SDK 前统一校验，避免：</p>
 * <ul>
 *     <li>业务把用户上传的文件名拼进 objectKey 时，通过 {@code ../}、开头的 {@code /} 或反斜杠覆盖其他用户或租户的对象；</li>
 *     <li>预签名 TTL 为 {@code null} 时 NPE，或超过 S3/MinIO 上限 7 天时在运行期才报错。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ObjectStorageArguments {

    /**
     * 预签名 URL 最短有效期。
     */
    public static final Duration MIN_PRESIGNED_TTL = Duration.ofSeconds(1);

    /**
     * 预签名 URL 最长有效期，S3 签名 V4 与 MinIO 的上限均为 7 天。
     */
    public static final Duration MAX_PRESIGNED_TTL = Duration.ofDays(7);

    /**
     * objectKey 最大 UTF-8 字节数（S3/OSS 上限 1024）。
     */
    public static final int MAX_OBJECT_KEY_BYTES = 1024;

    /**
     * 分片号上限（S3 / MinIO / OSS 均为 10000）。
     *
     * @since 4.4.0
     */
    public static final int MAX_PART_NUMBER = 10_000;

    /**
     * 单个用户元数据值的最大长度。
     *
     * @since 4.4.0
     */
    public static final int MAX_USER_METADATA_VALUE_LENGTH = 1024;

    private ObjectStorageArguments() {
    }

    /**
     * 校验列表前缀：为空表示整个存储桶，其余规则与对象 key 相同（允许以 {@code /} 结尾）。
     *
     * @param prefix 列表前缀，可为空
     * @return 规范化后的前缀，不为 {@code null}
     * @throws IllegalArgumentException 前缀以 / 开头、包含反斜杠、控制字符或 . / .. 路径段
     * @since 4.4.0
     */
    public static String requirePrefix(String prefix) {
        if (prefix == null || prefix.isEmpty()) {
            return "";
        }
        String probe = prefix.endsWith("/") ? prefix.substring(0, prefix.length() - 1) : prefix;
        if (probe.isEmpty()) {
            throw new IllegalArgumentException("prefix must not start with '/'");
        }
        requireObjectKey(probe);
        return prefix;
    }

    /**
     * 校验列表单页条数。
     *
     * @param limit 单页条数
     * @return 原值
     * @throws IllegalArgumentException 不在 1 到 {@link ObjectStorageClient#MAX_LIST_LIMIT} 之间
     * @since 4.4.0
     */
    public static int requireListLimit(int limit) {
        if (limit < 1 || limit > ObjectStorageClient.MAX_LIST_LIMIT) {
            throw new IllegalArgumentException(
                    "list limit must be between 1 and " + ObjectStorageClient.MAX_LIST_LIMIT);
        }
        return limit;
    }

    /**
     * 校验分片上传 ID：不能为空，不能包含路径分隔符和控制字符（本地实现会把它用作目录名）。
     *
     * @param uploadId 分片上传 ID
     * @return 原值
     * @throws IllegalArgumentException ID 为空或包含非法字符
     * @since 4.4.0
     */
    public static String requireUploadId(String uploadId) {
        if (uploadId == null || uploadId.isBlank()) {
            throw new IllegalArgumentException("uploadId must not be blank");
        }
        for (int i = 0; i < uploadId.length(); i++) {
            char ch = uploadId.charAt(i);
            if (ch == '/' || ch == '\\' || ch < 0x20 || ch == 0x7f) {
                throw new IllegalArgumentException("uploadId contains illegal characters");
            }
        }
        if (uploadId.equals(".") || uploadId.equals("..")) {
            throw new IllegalArgumentException("uploadId contains illegal characters");
        }
        return uploadId;
    }

    /**
     * 校验分片号。
     *
     * @param partNumber 分片号
     * @return 原值
     * @throws IllegalArgumentException 不在 1 到 {@link #MAX_PART_NUMBER} 之间
     * @since 4.4.0
     */
    public static int requirePartNumber(int partNumber) {
        if (partNumber < 1 || partNumber > MAX_PART_NUMBER) {
            throw new IllegalArgumentException("partNumber must be between 1 and " + MAX_PART_NUMBER);
        }
        return partNumber;
    }

    /**
     * 校验完成分片上传时的分片列表，并按分片号升序返回。
     *
     * @param parts 分片列表
     * @return 按分片号升序排列的不可变列表
     * @throws IllegalArgumentException 列表为空、含空元素、分片号非法或重复
     * @since 4.4.0
     */
    public static List<UploadedPart> requireParts(List<UploadedPart> parts) {
        if (parts == null || parts.isEmpty()) {
            throw new IllegalArgumentException("parts must not be empty");
        }
        List<UploadedPart> sorted = parts.stream()
                .peek(part -> {
                    if (part == null) {
                        throw new IllegalArgumentException("parts must not contain null");
                    }
                    requirePartNumber(part.partNumber());
                })
                .sorted(java.util.Comparator.comparingInt(UploadedPart::partNumber))
                .toList();
        for (int i = 1; i < sorted.size(); i++) {
            if (sorted.get(i).partNumber() == sorted.get(i - 1).partNumber()) {
                throw new IllegalArgumentException("duplicate partNumber " + sorted.get(i).partNumber());
            }
        }
        return sorted;
    }

    /**
     * 校验并规范化用户元数据：key 转小写，只允许字母、数字、{@code -}、{@code _}、{@code .}；
     * value 不能包含控制字符，长度不超过 {@link #MAX_USER_METADATA_VALUE_LENGTH}。
     *
     * <p>元数据最终会变成 HTTP 头（{@code x-amz-meta-*} / {@code x-oss-meta-*}），不做限制会形成头注入。</p>
     *
     * @param userMetadata 用户元数据，可为空
     * @return 规范化后的可变 Map（保持插入顺序），不为 {@code null}
     * @throws IllegalArgumentException key 或 value 不合法
     * @since 4.4.0
     */
    public static Map<String, String> requireUserMetadata(Map<String, String> userMetadata) {
        Map<String, String> normalized = new LinkedHashMap<>();
        if (userMetadata == null) {
            return normalized;
        }
        for (Map.Entry<String, String> entry : userMetadata.entrySet()) {
            String key = entry.getKey() == null ? "" : entry.getKey().trim().toLowerCase(Locale.ROOT);
            if (!key.matches("[a-z0-9._-]{1,128}")) {
                throw new IllegalArgumentException("user metadata key is not allowed: " + entry.getKey());
            }
            String value = entry.getValue() == null ? "" : entry.getValue();
            if (value.length() > MAX_USER_METADATA_VALUE_LENGTH) {
                throw new IllegalArgumentException("user metadata value too long: " + key);
            }
            for (int i = 0; i < value.length(); i++) {
                char ch = value.charAt(i);
                if (ch < 0x20 || ch == 0x7f) {
                    throw new IllegalArgumentException("user metadata value contains control characters: " + key);
                }
            }
            normalized.put(key, value);
        }
        return normalized;
    }

    /**
     * 校验 bucket 名称。
     */
    public static String requireBucket(String bucket) {
        if (bucket == null || bucket.isBlank()) {
            throw new IllegalArgumentException("bucket must not be blank");
        }
        return bucket;
    }

    /**
     * 校验对象 key。
     *
     * @throws IllegalArgumentException key 为空、过长、以 / 开头、包含反斜杠或控制字符、包含 . 或 .. 路径段
     */
    public static String requireObjectKey(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            throw new IllegalArgumentException("objectKey must not be blank");
        }
        if (objectKey.getBytes(StandardCharsets.UTF_8).length > MAX_OBJECT_KEY_BYTES) {
            throw new IllegalArgumentException("objectKey must not exceed " + MAX_OBJECT_KEY_BYTES + " bytes");
        }
        if (objectKey.startsWith("/")) {
            throw new IllegalArgumentException("objectKey must not start with '/'");
        }
        for (int i = 0; i < objectKey.length(); i++) {
            char ch = objectKey.charAt(i);
            if (ch == '\\') {
                throw new IllegalArgumentException("objectKey must not contain '\\'");
            }
            if (ch < 0x20 || ch == 0x7f) {
                throw new IllegalArgumentException("objectKey must not contain control characters");
            }
        }
        for (String segment : objectKey.split("/", -1)) {
            if (segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException("objectKey must not contain '.' or '..' path segments");
            }
        }
        return objectKey;
    }

    /**
     * 校验预签名 URL 有效期。
     *
     * @throws IllegalArgumentException TTL 为空或不在 1 秒到 7 天之间
     */
    public static Duration requirePresignedTtl(Duration ttl) {
        if (ttl == null || ttl.compareTo(MIN_PRESIGNED_TTL) < 0 || ttl.compareTo(MAX_PRESIGNED_TTL) > 0) {
            throw new IllegalArgumentException("presigned url ttl must be between 1s and 7d");
        }
        return ttl;
    }
}
