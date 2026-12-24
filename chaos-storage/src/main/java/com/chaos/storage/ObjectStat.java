package com.chaos.storage;

import java.time.Instant;
import java.util.Map;

/**
 * 已存储对象的元数据，由存储后端返回（不是调用方声明的值）。
 *
 * @param bucket 存储桶名称
 * @param objectKey 对象 key
 * @param size 实际字节数
 * @param contentType 存储时记录的内容类型，后端没有记录时为 {@code null}
 * @param lastModified 最后修改时间
 * @param etag 后端给出的实体标签（Local 为内容 SHA-256，MinIO / OSS 为服务端 ETag），未知时为 {@code null}
 * @param userMetadata 用户元数据，key 为小写；没有时为空 Map
 * @author Michael
 * @since 4.4.0
 */
public record ObjectStat(
        String bucket,
        String objectKey,
        long size,
        String contentType,
        Instant lastModified,
        String etag,
        Map<String, String> userMetadata
) {

    /**
     * 规范化用户元数据为不可变 Map。
     */
    public ObjectStat {
        userMetadata = userMetadata == null ? Map.of() : Map.copyOf(userMetadata);
    }
}
