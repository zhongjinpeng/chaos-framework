package com.chaos.storage;

import java.util.List;

/**
 * 一页对象列表。
 *
 * @param objects 本页对象，按 objectKey 字典序升序
 * @param nextCursor 下一页游标；没有更多对象时为 {@code null}。游标对调用方不透明，原样传回
 *                   {@link ObjectStorageClient#list(String, String, String, int)}
 * @author Michael
 * @since 4.4.0
 */
public record ObjectListing(List<ObjectStat> objects, String nextCursor) {

    /**
     * 规范化对象列表为不可变 List。
     */
    public ObjectListing {
        objects = objects == null ? List.of() : List.copyOf(objects);
    }

    /**
     * 是否还有下一页。
     *
     * @return 还有更多对象时返回 {@code true}
     */
    public boolean hasMore() {
        return nextCursor != null;
    }
}
