package com.chaos.autoconfigure.audit.jdbc;

import com.chaos.audit.DefaultAuditAttributeSanitizer;
import com.chaos.audit.jdbc.JdbcAuditEventPublisher;
import com.chaos.audit.jdbc.JdbcAuditEventRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * JDBC 审计持久化配置属性。
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.audit.jdbc")
public class ChaosAuditJdbcProperties {

    /**
     * 是否启用 JDBC 审计持久化。
     */
    private boolean enabled = false;

    /** 是否使用 IdGenerator 分配审计主键；默认 false 保留数据库生成主键的行为。启用后必须提供 IdGenerator Bean 和 BIGINT id 列。 */
    private boolean applicationGeneratedId = false;

    public boolean isApplicationGeneratedId() {
        return applicationGeneratedId;
    }

    public void setApplicationGeneratedId(boolean applicationGeneratedId) {
        this.applicationGeneratedId = applicationGeneratedId;
    }


    /**
     * 审计事件表名，支持 `table` 或 `schema.table` 格式。
     */
    @NotBlank(message = "chaos.audit.jdbc.table-name must not be blank")
    private String tableName = JdbcAuditEventPublisher.DEFAULT_TABLE_NAME;

    /**
     * 落库失败时是否直接抛出异常。
     */
    private boolean failFast = false;

    /**
     * 是否使用 REQUIRES_NEW 保存拒绝、失败或无业务事务的审计；已有事务中的 SUCCESS 始终加入业务事务。
     *
     * <p>默认 {@code true}：拒绝和失败审计不随业务回滚丢失；SUCCESS 与业务共同提交或回滚。关键成功审计须同时关闭 async 并开启 fail-fast。</p>
     */
    private boolean independentTransaction = true;

    /**
     * 租户上下文和查询条件都没有租户时，JdbcAuditEventRepository.find 是否拒绝查询。默认拒绝，避免后台任务或
     * 漏了租户解析的接口读到全部租户的审计；单租户应用可以关闭，跨租户管理端请调用 findAcrossTenants。
     */
    private boolean queryTenantRequired = true;

    /**
     * 审计查询与过期清理使用的分页语法：LIMIT_OFFSET（MySQL、PostgreSQL、H2 等）或
     * OFFSET_FETCH（Oracle 12c+、SQL Server 2012+、DB2）。
     */
    @NotNull(message = "chaos.audit.jdbc.pagination must not be null")
    private JdbcAuditEventRepository.Pagination pagination = JdbcAuditEventRepository.Pagination.LIMIT_OFFSET;

    /**
     * 敏感属性脱敏占位值。
     */
    @NotBlank(message = "chaos.audit.jdbc.mask-value must not be blank")
    private String maskValue = DefaultAuditAttributeSanitizer.DEFAULT_MASK_VALUE;

    /**
     * 按属性名包含匹配的敏感字段关键字（属性名去掉 {@code _ - .} 并转小写后匹配）。
     *
     * <p>{@code code}、{@code pin} 等短关键字按精确匹配内置处理，不要加入该列表，否则会误伤 {@code orderCode} 等字段。</p>
     */
    private List<String> sensitiveKeywords = new ArrayList<>(DefaultAuditAttributeSanitizer.DEFAULT_SENSITIVE_KEYWORDS);

    /**
     * 审计事件保留期，超过的记录由定时任务分批删除；为空表示不清理。合规要求长期保留时先归档再设置。
     */
    private Duration retention;

    /**
     * 过期清理间隔。
     */
    @NotNull(message = "chaos.audit.jdbc.cleanup-interval must not be null")
    private Duration cleanupInterval = Duration.ofHours(1);

    /**
     * 过期清理每批删除条数。
     */
    @Min(value = 1, message = "chaos.audit.jdbc.cleanup-batch-size must be positive")
    private int cleanupBatchSize = 1000;

    /**
     * 审计事件运维查询 Actuator 端点配置。
     */
    @Valid
    @NotNull(message = "chaos.audit.jdbc.query-endpoint must not be null")
    private QueryEndpoint queryEndpoint = new QueryEndpoint();

    public Duration getRetention() {
        return retention;
    }

    public void setRetention(Duration retention) {
        this.retention = retention;
    }

    public Duration getCleanupInterval() {
        return cleanupInterval;
    }

    public void setCleanupInterval(Duration cleanupInterval) {
        this.cleanupInterval = cleanupInterval;
    }

    public int getCleanupBatchSize() {
        return cleanupBatchSize;
    }

    public void setCleanupBatchSize(int cleanupBatchSize) {
        this.cleanupBatchSize = cleanupBatchSize;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getTableName() {
        return tableName;
    }

    public void setTableName(String tableName) {
        this.tableName = tableName;
    }

    public boolean isFailFast() {
        return failFast;
    }

    public void setFailFast(boolean failFast) {
        this.failFast = failFast;
    }

    public boolean isIndependentTransaction() {
        return independentTransaction;
    }

    public void setIndependentTransaction(boolean independentTransaction) {
        this.independentTransaction = independentTransaction;
    }

    public boolean isQueryTenantRequired() {
        return queryTenantRequired;
    }

    public void setQueryTenantRequired(boolean queryTenantRequired) {
        this.queryTenantRequired = queryTenantRequired;
    }

    public JdbcAuditEventRepository.Pagination getPagination() {
        return pagination;
    }

    public void setPagination(JdbcAuditEventRepository.Pagination pagination) {
        this.pagination = pagination;
    }

    public String getMaskValue() {
        return maskValue;
    }

    public void setMaskValue(String maskValue) {
        this.maskValue = maskValue;
    }

    public List<String> getSensitiveKeywords() {
        return sensitiveKeywords;
    }

    public void setSensitiveKeywords(List<String> sensitiveKeywords) {
        this.sensitiveKeywords = sensitiveKeywords == null ? new ArrayList<>() : sensitiveKeywords;
    }

    public QueryEndpoint getQueryEndpoint() {
        return queryEndpoint;
    }

    public void setQueryEndpoint(QueryEndpoint queryEndpoint) {
        this.queryEndpoint = queryEndpoint == null ? new QueryEndpoint() : queryEndpoint;
    }

    /**
     * 审计事件运维查询 Actuator 端点配置。
     */
    public static class QueryEndpoint {

        /**
         * 是否启用 {@code chaosAuditEvents} Actuator 查询端点（默认关闭）。
         */
        private boolean enabled = false;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }
}
