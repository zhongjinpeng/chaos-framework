package com.chaos.autoconfigure.number;

import com.chaos.core.number.BusinessNumberRule;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 业务单号配置。
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.number")
public class ChaosNumberProperties {

    /**
     * 计数器存储：memory（仅开发，重启后重复）、redis（INCR，需开启 AOF）或 jdbc（数据库号段）。
     */
    @NotNull(message = "chaos.number.store must not be null")
    private Store store = Store.MEMORY;

    /**
     * 计算日期与重置周期的时区，所有实例必须一致；为空时使用系统时区。
     */
    private String zone;

    /**
     * 单号规则：规则编码 → 规则。
     */
    @NotNull(message = "chaos.number.rules must not be null")
    private Map<String, @Valid Rule> rules = new LinkedHashMap<>();

    /**
     * JDBC 号段配置。
     */
    @Valid
    @NotNull(message = "chaos.number.jdbc must not be null")
    private Jdbc jdbc = new Jdbc();

    public Store getStore() {
        return store;
    }

    public void setStore(Store store) {
        this.store = store == null ? Store.MEMORY : store;
    }

    public String getZone() {
        return zone;
    }

    public void setZone(String zone) {
        this.zone = zone;
    }

    public Map<String, Rule> getRules() {
        return rules;
    }

    public void setRules(Map<String, Rule> rules) {
        this.rules = rules == null ? new LinkedHashMap<>() : rules;
    }

    public Jdbc getJdbc() {
        return jdbc;
    }

    public void setJdbc(Jdbc jdbc) {
        this.jdbc = jdbc == null ? new Jdbc() : jdbc;
    }

    /**
     * 转换为规则列表。
     *
     * @return 规则
     */
    public List<BusinessNumberRule> toRules() {
        return rules.entrySet().stream()
                .map(entry -> new BusinessNumberRule(entry.getKey(), entry.getValue().getPrefix(),
                        entry.getValue().getDatePattern(), entry.getValue().getSequenceLength(),
                        entry.getValue().getReset(), entry.getValue().isTenantScoped()))
                .toList();
    }

    /**
     * 计数器存储类型。
     */
    public enum Store {
        /** 内存，仅开发。 */
        MEMORY,
        /** Redis INCR。 */
        REDIS,
        /** 数据库号段。 */
        JDBC
    }

    /**
     * 单号规则。
     */
    public static class Rule {

        /**
         * 前缀，如 ORD。
         */
        private String prefix = "";

        /**
         * 日期格式，如 yyyyMMdd；为空表示不含日期。
         */
        private String datePattern = "yyyyMMdd";

        /**
         * 流水位数，不足左补 0。
         */
        @Min(value = 1, message = "chaos.number.rules.*.sequence-length must be >= 1")
        private int sequenceLength = 6;

        /**
         * 流水重置周期：never / daily / monthly / yearly。
         */
        @NotNull(message = "chaos.number.rules.*.reset must not be null")
        private BusinessNumberRule.ResetPeriod reset = BusinessNumberRule.ResetPeriod.DAILY;

        /**
         * 是否按租户分别计数。
         */
        private boolean tenantScoped = false;

        public String getPrefix() {
            return prefix;
        }

        public void setPrefix(String prefix) {
            this.prefix = prefix;
        }

        public String getDatePattern() {
            return datePattern;
        }

        public void setDatePattern(String datePattern) {
            this.datePattern = datePattern;
        }

        public int getSequenceLength() {
            return sequenceLength;
        }

        public void setSequenceLength(int sequenceLength) {
            this.sequenceLength = sequenceLength;
        }

        public BusinessNumberRule.ResetPeriod getReset() {
            return reset;
        }

        public void setReset(BusinessNumberRule.ResetPeriod reset) {
            this.reset = reset;
        }

        public boolean isTenantScoped() {
            return tenantScoped;
        }

        public void setTenantScoped(boolean tenantScoped) {
            this.tenantScoped = tenantScoped;
        }
    }

    /**
     * JDBC 号段配置。
     */
    public static class Jdbc {

        /**
         * 表名。
         */
        @NotBlank(message = "chaos.number.jdbc.table-name must not be blank")
        private String tableName = "chaos_sequence";

        /**
         * 每次分配的号段大小；越大访问数据库越少，重启后跳号越多。1 表示严格连续。
         */
        @Min(value = 1, message = "chaos.number.jdbc.step must be >= 1")
        private int step = 100;

        /**
         * 历史周期计数记录的保留时长，配置后定时清理已结束周期（按日、按月、按年重置）的记录；不配置则不清理。
         * 至少 2 天，避免时钟偏差或跨时区实例仍在使用的周期被删除后重新从 1 计数。永不重置的规则不受影响。
         */
        private Duration retention;

        /**
         * 清理间隔，仅在配置 retention 后生效。
         */
        @NotNull(message = "chaos.number.jdbc.cleanup-interval must not be null")
        private Duration cleanupInterval = Duration.ofDays(1);

        /**
         * 每次清理最多删除的记录数。
         */
        @Min(value = 1, message = "chaos.number.jdbc.cleanup-batch-size must be >= 1")
        private int cleanupBatchSize = 1000;

        @AssertTrue(message = "chaos.number.jdbc.retention must be at least 2 days and cleanup-interval must be positive")
        boolean isCleanupValid() {
            return (retention == null || retention.compareTo(Duration.ofDays(2)) >= 0)
                    && (cleanupInterval == null || cleanupInterval.isPositive());
        }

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

        public String getTableName() {
            return tableName;
        }

        public void setTableName(String tableName) {
            this.tableName = tableName;
        }

        public int getStep() {
            return step;
        }

        public void setStep(int step) {
            this.step = step;
        }
    }
}
