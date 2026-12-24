package com.chaos.autoconfigure.audit;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 审计模块配置属性。
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.audit")
public class ChaosAuditProperties {

    /**
     * 异步发布配置。
     */
    @Valid
    @NotNull(message = "chaos.audit.async must not be null")
    private Async async = new Async();

    /**
     * 审计属性脱敏配置。
     */
    @Valid
    @NotNull(message = "chaos.audit.sanitizer must not be null")
    private Sanitizer sanitizer = new Sanitizer();

    public Sanitizer getSanitizer() {
        return sanitizer;
    }

    public void setSanitizer(Sanitizer sanitizer) {
        this.sanitizer = sanitizer == null ? new Sanitizer() : sanitizer;
    }

    public Async getAsync() {
        return async;
    }

    public void setAsync(Async async) {
        this.async = async == null ? new Async() : async;
    }

    /**
     * 异步审计发布配置。
     */
    public static class Async {

        /**
         * 是否异步发布审计事件。
         *
         * <p>默认关闭，保持同步写入的既有行为。<b>开启 {@code chaos.audit.jdbc.enabled=true} 落库时强烈建议开启</b>：
         * 同步模式下每次登录、每次权限拒绝都是请求线程内的一次数据库写入，扫描器批量打未授权接口
         * 会把审计写入变成可被外部触发的放大点。</p>
         */
        private boolean enabled = false;

        /**
         * 待发布事件队列容量。
         *
         * <p>队列满时丢弃新事件并计入 {@code chaos.audit.events{outcome="dropped"}}，绝不阻塞业务线程：
         * 队列满说明下游已经跟不上，此时阻塞业务只会把下游故障放大成全站故障。
         * 合规要求零丢失时应关闭异步，或改用 MQ 实现。</p>
         */
        @Min(value = 1, message = "chaos.audit.async.queue-capacity must be positive")
        private int queueCapacity = 10_000;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getQueueCapacity() {
            return queueCapacity;
        }

        public void setQueueCapacity(int queueCapacity) {
            this.queueCapacity = queueCapacity;
        }
    }

    /**
     * 审计属性脱敏配置：在内置关键字之上追加业务关键字，日志审计与 JDBC 审计共用。
     *
     * @since 4.4.0
     */
    public static class Sanitizer {

        /**
         * 追加的敏感属性名关键字（包含匹配，属性名去掉 _ - . 并转小写后比较），命中后整体打码。
         */
        private List<String> additionalSensitiveKeywords = new ArrayList<>();

        /**
         * 追加的敏感属性名（精确匹配），适合 code、pin 这类包含匹配会误伤业务字段的短名字。
         */
        private List<String> additionalExactKeys = new ArrayList<>();

        /**
         * 是否对手机号、证件号、银行卡号等个人标识属性部分打码（保留前 3 位和后 4 位）。
         */
        private boolean maskPersonalIdentifiers = true;

        /**
         * 追加的个人标识属性名关键字（包含匹配），命中后部分打码。
         */
        private List<String> additionalPersonalIdentifierKeywords = new ArrayList<>();

        public List<String> getAdditionalSensitiveKeywords() {
            return additionalSensitiveKeywords;
        }

        public void setAdditionalSensitiveKeywords(List<String> additionalSensitiveKeywords) {
            this.additionalSensitiveKeywords =
                    additionalSensitiveKeywords == null ? new ArrayList<>() : additionalSensitiveKeywords;
        }

        public List<String> getAdditionalExactKeys() {
            return additionalExactKeys;
        }

        public void setAdditionalExactKeys(List<String> additionalExactKeys) {
            this.additionalExactKeys = additionalExactKeys == null ? new ArrayList<>() : additionalExactKeys;
        }

        public boolean isMaskPersonalIdentifiers() {
            return maskPersonalIdentifiers;
        }

        public void setMaskPersonalIdentifiers(boolean maskPersonalIdentifiers) {
            this.maskPersonalIdentifiers = maskPersonalIdentifiers;
        }

        public List<String> getAdditionalPersonalIdentifierKeywords() {
            return additionalPersonalIdentifierKeywords;
        }

        public void setAdditionalPersonalIdentifierKeywords(List<String> additionalPersonalIdentifierKeywords) {
            this.additionalPersonalIdentifierKeywords = additionalPersonalIdentifierKeywords == null
                    ? new ArrayList<>() : additionalPersonalIdentifierKeywords;
        }
    }
}
