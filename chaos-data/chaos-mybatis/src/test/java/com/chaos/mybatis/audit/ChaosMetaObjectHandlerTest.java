package com.chaos.mybatis.audit;

import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.chaos.mybatis.entity.BaseEntity;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.reflection.MetaObject;
import org.apache.ibatis.reflection.SystemMetaObject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 审计字段填充测试。
 */
class ChaosMetaObjectHandlerTest {

    @BeforeAll
    static void initTableInfo() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, ""), SampleEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, ""), BooleanLogicEntity.class);
    }

    /**
     * 不依赖 security 时也应填充时间和逻辑删除标记，操作人来自提供者。
     */
    @Test
    void shouldFillTimestampsAndDeletedWithoutSecurity() {
        SampleEntity entity = new SampleEntity();
        MetaObject metaObject = SystemMetaObject.forObject(entity);
        Clock fixedClock = Clock.fixed(Instant.parse("2026-06-01T10:00:00Z"), ZoneOffset.UTC);

        ChaosMetaObjectHandler handler = new ChaosMetaObjectHandler(() -> "10001", fixedClock);
        handler.insertFill(metaObject);

        assertThat(entity.getCreatedAt()).isEqualTo(LocalDateTime.of(2026, 6, 1, 10, 0));
        assertThat(entity.getUpdatedAt()).isEqualTo(LocalDateTime.of(2026, 6, 1, 10, 0));
        assertThat(entity.getDeleted()).isZero();
        assertThat(entity.getCreatedBy()).isEqualTo("10001");

        entity.setUpdatedAt(null);
        entity.setUpdatedBy(null);
        handler.updateFill(SystemMetaObject.forObject(entity));
        assertThat(entity.getUpdatedAt()).isEqualTo(LocalDateTime.of(2026, 6, 1, 10, 0));
        assertThat(entity.getUpdatedBy()).isEqualTo("10001");
    }

    /**
     * 更新时总是刷新更新时间和更新人（"先查出、修改、再 updateById"时实体带着旧值）；
     * 插入时客户端传入的创建人、更新人被当前操作人覆盖，避免审计人被伪造。
     */
    @Test
    void shouldOverwriteStaleUpdateFieldsAndForgedAuditors() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-06-01T10:00:00Z"), ZoneOffset.UTC);
        ChaosMetaObjectHandler handler = new ChaosMetaObjectHandler(() -> "10001", fixedClock);

        SampleEntity forged = new SampleEntity();
        forged.setCreatedBy("admin");
        forged.setUpdatedBy("admin");
        handler.insertFill(SystemMetaObject.forObject(forged));
        assertThat(forged.getCreatedBy()).isEqualTo("10001");
        assertThat(forged.getUpdatedBy()).isEqualTo("10001");

        SampleEntity loaded = new SampleEntity();
        loaded.setUpdatedAt(LocalDateTime.of(2020, 1, 1, 0, 0));
        loaded.setUpdatedBy("someone-else");
        handler.updateFill(SystemMetaObject.forObject(loaded));
        assertThat(loaded.getUpdatedAt()).isEqualTo(LocalDateTime.of(2026, 6, 1, 10, 0));
        assertThat(loaded.getUpdatedBy()).isEqualTo("10001");

        SampleEntity anonymous = new SampleEntity();
        anonymous.setUpdatedBy("previous");
        new ChaosMetaObjectHandler(() -> "", fixedClock).updateFill(SystemMetaObject.forObject(anonymous));
        assertThat(anonymous.getUpdatedBy()).isEqualTo("previous");
    }

    /**
     * 取不到操作人时字段保持为空，而不是写入空字符串；已有逻辑删除值不覆盖；支持布尔逻辑删除。
     */
    @Test
    void shouldLeaveAuditorEmptyWhenUnknownAndSupportBooleanLogicDelete() {
        SampleEntity entity = new SampleEntity();
        entity.setDeleted(1);

        new ChaosMetaObjectHandler(() -> "").insertFill(SystemMetaObject.forObject(entity));

        assertThat(entity.getCreatedBy()).isNull();
        assertThat(entity.getDeleted()).isEqualTo(1);

        BooleanLogicEntity boolEntity = new BooleanLogicEntity();
        new ChaosMetaObjectHandler().insertFill(SystemMetaObject.forObject(boolEntity));
        assertThat(boolEntity.getDeletedFlag()).isTrue();
    }

    /**
     * 布尔逻辑删除测试实体。
     */
    public static class BooleanLogicEntity {
        private Long id;

        @TableLogic(value = "true", delval = "false")
        private Boolean deletedFlag;

        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }

        public Boolean getDeletedFlag() {
            return deletedFlag;
        }

        public void setDeletedFlag(Boolean deletedFlag) {
            this.deletedFlag = deletedFlag;
        }
    }

    /**
     * 新增时创建时间由服务端生成，客户端带来的值（伪造成一年前）被覆盖；需要保留原始时间的导入场景显式开启保留。
     */
    @Test
    void shouldOverwriteClientSuppliedInsertTimeUnlessPreserved() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-06-01T10:00:00Z"), ZoneOffset.UTC);
        LocalDateTime forged = LocalDateTime.of(2020, 1, 1, 0, 0);

        SampleEntity forgedEntity = new SampleEntity();
        forgedEntity.setCreatedAt(forged);
        forgedEntity.setUpdatedAt(forged);
        new ChaosMetaObjectHandler(() -> "10001", fixedClock).insertFill(SystemMetaObject.forObject(forgedEntity));
        assertThat(forgedEntity.getCreatedAt()).isEqualTo(LocalDateTime.of(2026, 6, 1, 10, 0));
        assertThat(forgedEntity.getUpdatedAt()).isEqualTo(LocalDateTime.of(2026, 6, 1, 10, 0));

        SampleEntity imported = new SampleEntity();
        imported.setCreatedAt(forged);
        ChaosMetaObjectHandler preserving = new ChaosMetaObjectHandler(() -> "10001", fixedClock);
        preserving.setPreserveInsertTime(true);
        preserving.insertFill(SystemMetaObject.forObject(imported));
        assertThat(imported.getCreatedAt()).isEqualTo(forged);
        assertThat(imported.getUpdatedAt()).isEqualTo(LocalDateTime.of(2026, 6, 1, 10, 0));
    }

    /**
     * 创建人字段是 Long 的实体也能填充：字符串操作人转换成数字，而不是因为类型不匹配被静默跳过。
     */
    @Test
    void shouldConvertOperatorToNumericAuditorColumns() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), NumericAuditEntity.class);
        NumericAuditEntity entity = new NumericAuditEntity();

        new ChaosMetaObjectHandler(() -> "10001", Clock.systemUTC()).insertFill(SystemMetaObject.forObject(entity));

        assertThat(entity.createdBy).isEqualTo(10001L);
        assertThat(entity.updatedBy).isEqualTo(10001L);

        NumericAuditEntity nonNumeric = new NumericAuditEntity();
        new ChaosMetaObjectHandler(() -> "svc-order", Clock.systemUTC())
                .insertFill(SystemMetaObject.forObject(nonNumeric));
        assertThat(nonNumeric.createdBy).isNull();
    }

    @com.baomidou.mybatisplus.annotation.TableName("numeric_audit_entity")
    public static class NumericAuditEntity {

        private Long id;

        @com.baomidou.mybatisplus.annotation.TableField(
                fill = com.baomidou.mybatisplus.annotation.FieldFill.INSERT)
        private Long createdBy;

        @com.baomidou.mybatisplus.annotation.TableField(
                fill = com.baomidou.mybatisplus.annotation.FieldFill.INSERT_UPDATE)
        private Long updatedBy;

        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }

        public Long getCreatedBy() {
            return createdBy;
        }

        public void setCreatedBy(Long createdBy) {
            this.createdBy = createdBy;
        }

        public Long getUpdatedBy() {
            return updatedBy;
        }

        public void setUpdatedBy(Long updatedBy) {
            this.updatedBy = updatedBy;
        }
    }

    /**
     * 测试实体。
     */
    public static class SampleEntity extends BaseEntity {

        private Long id;

        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }
    }
}
