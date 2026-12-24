package com.chaos.mybatis.audit;

import com.baomidou.mybatisplus.core.handlers.MetaObjectHandler;
import com.baomidou.mybatisplus.core.metadata.TableFieldInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.ibatis.reflection.MetaObject;

/**
 * MyBatis Plus 审计字段自动填充处理器。
 *
 * <p>时间字段和逻辑删除标记总是填充（新增时间默认覆盖实体上已有的值，防止客户端伪造）；操作人来自 {@link AuditorProvider}，取不到时保持为空。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ChaosMetaObjectHandler implements MetaObjectHandler {

    private static final System.Logger LOGGER = System.getLogger(ChaosMetaObjectHandler.class.getName());

    private final AuditorProvider auditorProvider;

    private final Clock clock;

    private final Set<String> reportedTypeMismatches = ConcurrentHashMap.newKeySet();

    private volatile boolean preserveInsertTime;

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
     * 设置新增时是否保留实体上已有的 {@code createdAt} / {@code updatedAt}。
     *
     * <p>默认 {@code false}：新增时间总是覆盖为当前时间，实体由客户端 DTO 拷贝而来时请求无法伪造创建时间。
     * 数据迁移、历史数据导入需要保留原始时间时设为 {@code true}（{@code chaos.mybatis.preserve-insert-time=true}）。</p>
     *
     * @param preserveInsertTime 是否保留已有的新增时间
     * @since 4.4.0
     */
    public void setPreserveInsertTime(boolean preserveInsertTime) {
        this.preserveInsertTime = preserveInsertTime;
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
     * 实体常由客户端 DTO 拷贝而来，否则审计人可以被请求伪造。时间字段同理默认覆盖为当前时间；
     * 数据迁移需要保留原始时间时通过 {@link #setPreserveInsertTime(boolean)} 关闭覆盖。</p>
     *
     * <p>{@code createdBy} / {@code updatedBy} 字段类型为 {@code Long} / {@code Integer} 时会把操作人转换为数值再填充；
     * 无法转换（例如字段是 {@code Long} 而操作人是用户名）时不填充并输出一次告警。</p>
     */
    @Override
    public void insertFill(MetaObject metaObject) {
        LocalDateTime now = LocalDateTime.now(clock);
        String auditor = auditor();
        if (preserveInsertTime) {
            strictInsertFill(metaObject, "createdAt", LocalDateTime.class, now);
            strictInsertFill(metaObject, "updatedAt", LocalDateTime.class, now);
        } else {
            forceFill(metaObject, "createdAt", now, true);
            forceFill(metaObject, "updatedAt", now, true);
        }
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
     * 覆盖写入声明了对应 {@code fill} 策略的字段；字段不存在或未声明填充时不做任何事。
     * 字段类型与值不一致时先尝试转换（字符串操作人转数值），转换不了则不填充并对该字段输出一次告警。
     */
    private void forceFill(MetaObject metaObject, String property, Object value, boolean insert) {
        TableInfo tableInfo = findTableInfo(metaObject);
        if (tableInfo == null || !metaObject.hasSetter(property)) {
            return;
        }
        TableFieldInfo declared = tableInfo.getFieldList().stream()
                .filter(field -> field.getProperty().equals(property)
                        && (insert ? field.isWithInsertFill() : field.isWithUpdateFill()))
                .findFirst()
                .orElse(null);
        if (declared == null) {
            return;
        }
        Class<?> type = declared.getPropertyType();
        if (type.isInstance(value)) {
            metaObject.setValue(property, value);
            return;
        }
        Object converted = value instanceof String text ? convertAuditor(text, type) : null;
        if (converted != null) {
            metaObject.setValue(property, converted);
            return;
        }
        String mismatch = tableInfo.getTableName() + "." + property;
        if (reportedTypeMismatches.add(mismatch)) {
            LOGGER.log(System.Logger.Level.WARNING,
                    "审计字段 {0} 的类型 {1} 与填充值类型 {2} 不匹配且无法转换，该字段不会被自动填充；"
                            + "请把字段改为 String，或提供返回数值型用户 ID 的 AuditorProvider",
                    mismatch, type.getName(), value.getClass().getName());
        }
    }

    private static Object convertAuditor(String auditor, Class<?> type) {
        try {
            if (type == Long.class || type == long.class) {
                return Long.valueOf(auditor.trim());
            }
            if (type == Integer.class || type == int.class) {
                return Integer.valueOf(auditor.trim());
            }
        } catch (NumberFormatException ex) {
            return null;
        }
        return null;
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
