package com.chaos.mybatis.audit;

import com.baomidou.mybatisplus.core.handlers.MetaObjectHandler;
import com.baomidou.mybatisplus.core.metadata.TableFieldInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Objects;
import org.apache.ibatis.reflection.MetaObject;

/**
 * MyBatis Plus 审计字段自动填充处理器。
 *
 * <p>时间字段和逻辑删除标记总是填充；操作人来自 {@link AuditorProvider}，取不到时保持为空。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ChaosMetaObjectHandler implements MetaObjectHandler {

    private final AuditorProvider auditorProvider;

    private final Clock clock;

    /**
     * 使用默认操作人提供者（读取 {@link com.chaos.core.context.RequestContext}）和系统默认时钟。
     */
    public ChaosMetaObjectHandler() {
        this(defaultAuditorProvider(), Clock.systemDefaultZone());
    }

    /**
     * 使用指定操作人提供者和系统默认时钟。
     */
    public ChaosMetaObjectHandler(AuditorProvider auditorProvider) {
        this(auditorProvider, Clock.systemDefaultZone());
    }

    /**
     * 使用指定操作人提供者和业务时钟。
     */
    public ChaosMetaObjectHandler(AuditorProvider auditorProvider, Clock clock) {
        this.auditorProvider = Objects.requireNonNull(auditorProvider, "auditorProvider must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /**
     * 默认操作人提供者。
     *
     * <p>不再按 classpath 探测 chaos-security：登录用户来源通过 {@link LoginUserAuditorProvider} 由自动装配显式组合。</p>
     */
    public static AuditorProvider defaultAuditorProvider() {
        return new RequestContextAuditorProvider();
    }

    /**
     * 新增数据时填充创建人、创建时间、更新人、更新时间和逻辑删除标记。
     *
     * <p>能取到当前操作人时，{@code createdBy} / {@code updatedBy} 总是覆盖为当前操作人，不采用实体上已有的值：
     * 实体常由客户端 DTO 拷贝而来，否则审计人可以被请求伪造。时间字段只在为空时填充，便于数据迁移保留原始时间。</p>
     */
    @Override
    public void insertFill(MetaObject metaObject) {
        LocalDateTime now = LocalDateTime.now(clock);
        String auditor = auditor();
        strictInsertFill(metaObject, "createdAt", LocalDateTime.class, now);
        strictInsertFill(metaObject, "updatedAt", LocalDateTime.class, now);
        if (auditor != null) {
            forceFill(metaObject, "createdBy", auditor, true);
            forceFill(metaObject, "updatedBy", auditor, true);
        }
        fillInitialVersion(metaObject);
        fillLogicNotDeleted(metaObject);
    }

    /**
     * 为带有 {@code @Version} 乐观锁注解且初始值为空的实体自动填充初始版本号 {@code 0}，
     * 避免插入 {@code NULL} 导致后续 {@code WHERE version = ?} 更新恒不命中。
     */
    private void fillInitialVersion(MetaObject metaObject) {
        TableInfo tableInfo = findTableInfo(metaObject);
        if (tableInfo != null && tableInfo.isWithVersion() && tableInfo.getVersionFieldInfo() != null) {
            TableFieldInfo versionField = tableInfo.getVersionFieldInfo();
            String prop = versionField.getProperty();
            if (metaObject.hasSetter(prop) && metaObject.getValue(prop) == null) {
                Object zero = convert("0", versionField.getPropertyType());
                if (zero != null) {
                    metaObject.setValue(prop, zero);
                }
            }
            return;
        }
        if (metaObject.hasSetter("version") && metaObject.getValue("version") == null) {
            Class<?> setterType = metaObject.getSetterType("version");
            Object zero = convert("0", setterType);
            if (zero != null) {
                metaObject.setValue("version", zero);
            }
        }
    }

    /**
     * 更新数据时填充更新人和更新时间。
     *
     * <p>总是覆盖实体上已有的值：常见的"先查出、修改、再 {@code updateById}"写法里，实体带着查询出来的旧值，
     * 只在字段为空时填充会让更新时间和更新人一直停在第一次写入。取不到当前操作人时保留原来的 {@code updatedBy}。</p>
     */
    @Override
    public void updateFill(MetaObject metaObject) {
        forceFill(metaObject, "updatedAt", LocalDateTime.now(clock), false);
        String auditor = auditor();
        if (auditor != null) {
            forceFill(metaObject, "updatedBy", auditor, false);
        }
    }

    /**
     * 覆盖写入声明了对应 {@code fill} 策略的字段；字段不存在、未声明填充或类型不匹配时不做任何事。
     */
    private void forceFill(MetaObject metaObject, String property, Object value, boolean insert) {
        TableInfo tableInfo = findTableInfo(metaObject);
        if (tableInfo == null || !metaObject.hasSetter(property)) {
            return;
        }
        boolean declared = tableInfo.getFieldList().stream()
                .anyMatch(field -> field.getProperty().equals(property)
                        && (insert ? field.isWithInsertFill() : field.isWithUpdateFill())
                        && field.getPropertyType().isInstance(value));
        if (declared) {
            metaObject.setValue(property, value);
        }
    }

    /**
     * 填充逻辑删除字段的“未删除”值。
     *
     * <p>{@code @TableLogic} 字段没有 {@code fill} 属性，{@code strictInsertFill} 对它不生效；值为 null 时 MyBatis Plus
     * 插入会跳过该列，表没有默认值就会写入 NULL，之后 {@code deleted = 0} 的查询查不到这行数据。</p>
     */
    private void fillLogicNotDeleted(MetaObject metaObject) {
        TableInfo tableInfo = findTableInfo(metaObject);
        if (tableInfo == null || !tableInfo.isWithLogicDelete()) {
            return;
        }
        TableFieldInfo field = tableInfo.getLogicDeleteFieldInfo();
        if (!metaObject.hasSetter(field.getProperty()) || metaObject.getValue(field.getProperty()) != null) {
            return;
        }
        Object value = convert(field.getLogicNotDeleteValue(), field.getPropertyType());
        if (value != null) {
            metaObject.setValue(field.getProperty(), value);
        }
    }

    private static Object convert(String value, Class<?> type) {
        if (value == null || "null".equalsIgnoreCase(value)) {
            return null;
        }
        if (type == Integer.class || type == int.class) {
            return Integer.valueOf(value);
        }
        if (type == Long.class || type == long.class) {
            return Long.valueOf(value);
        }
        if (type == Boolean.class || type == boolean.class) {
            return "1".equals(value) || Boolean.parseBoolean(value);
        }
        if (type == String.class) {
            return value;
        }
        return null;
    }

    private String auditor() {
        String auditor = auditorProvider.currentAuditor();
        return auditor == null || auditor.isBlank() ? null : auditor;
    }
}
