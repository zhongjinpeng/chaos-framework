package com.chaos.core.change;

import com.chaos.core.annotation.Beta;
import java.util.List;
import java.util.Objects;

/**
 * 一条实体变更。
 *
 * @param entity 实体展示名
 * @param entityId 主键
 * @param type 变更类型
 * @param fields 字段变更：新增时 before 为空，删除时 after 为空
 * @author Michael
 * @since 1.0.0
 */
@Beta
public record DataChange(String entity, String entityId, Type type, List<FieldChange> fields) {

    /**
     * 复制字段列表。
     */
    public DataChange {
        Objects.requireNonNull(entity, "entity must not be null");
        Objects.requireNonNull(type, "type must not be null");
        fields = fields == null ? List.of() : List.copyOf(fields);
    }

    /**
     * 变更类型。
     */
    public enum Type {
        /** 新增。 */
        CREATE,
        /** 修改。 */
        UPDATE,
        /** 删除（含逻辑删除）。 */
        DELETE
    }

    /**
     * 字段变更。
     *
     * @param field 字段（Java 属性名）
     * @param before 修改前的值（字符串形式，过长截断）
     * @param after 修改后的值
     */
    public record FieldChange(String field, String before, String after) {
    }
}
