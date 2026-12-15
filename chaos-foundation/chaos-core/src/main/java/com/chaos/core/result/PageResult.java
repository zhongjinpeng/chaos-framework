package com.chaos.core.result;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * 标准分页查询结果。
 *
 * @param records 当前页数据
 * @param total 总记录数
 * @param pageNo 当前页码
 * @param pageSize 每页记录数
 * @param <T> 记录类型
 * @author Michael
 * @since 1.0.0
 */
public record PageResult<T>(List<T> records, long total, long pageNo, long pageSize) {

    /**
     * 防御性复制分页数据，避免响应对象创建后被外部修改。
     */
    public PageResult {
        records = List.copyOf(records);
    }

    /**
     * 转换当前页的记录类型，同时保留分页元数据。
     *
     * @param mapper 记录转换函数
     * @param <R> 目标记录类型
     * @return 转换后的分页结果
     */
    public <R> PageResult<R> map(Function<? super T, ? extends R> mapper) {
        Objects.requireNonNull(mapper, "mapper must not be null");
        return new PageResult<>(records.stream().<R>map(mapper).toList(), total, pageNo, pageSize);
    }

    /**
     * 计算总页数。
     *
     * @return 总页数（无记录时返回 {@code 0}）
     */
    public long totalPages() {
        if (total <= 0 || pageSize <= 0) {
            return 0L;
        }
        return (total + pageSize - 1) / pageSize;
    }

    /**
     * 判断是否存在下一页数据。
     *
     * @return 存在后续页时返回 {@code true}
     */
    public boolean hasNext() {
        return pageNo > 0 && pageSize > 0 && pageNo * pageSize < total;
    }

    /**
     * 构造空分页结果。
     *
     * @param query 分页查询参数
     * @param <T> 记录类型
     * @return 空分页结果
     */
    public static <T> PageResult<T> empty(PageQuery query) {
        Objects.requireNonNull(query, "query must not be null");
        return new PageResult<>(List.of(), 0L, query.pageNo(), query.pageSize());
    }
}
