package com.chaos.autoconfigure.diagnostics;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Chaos 启动诊断配置。
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.diagnostics")
public class ChaosDiagnosticsProperties {

    /**
     * 是否启用启动诊断：启动报告、Web 运行栈混用检查（Servlet 与 WebFlux 模块同时出现时阻断启动）
     * 与 JDBC outbox 表结构检查，默认开启。旧配置键检查与 {@code chaosRuntime} 健康组件不受此开关影响。
     */
    private boolean enabled = true;

    /**
     * 启动报告配置。
     */
    @Valid
    @NotNull(message = "chaos.diagnostics.startup-report must not be null")
    private StartupReport startupReport = new StartupReport();

    /**
     * 运行环境健康详情配置。
     */
    @Valid
    @NotNull(message = "chaos.diagnostics.runtime-health must not be null")
    private RuntimeHealth runtimeHealth = new RuntimeHealth();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public StartupReport getStartupReport() {
        return startupReport;
    }

    public void setStartupReport(StartupReport startupReport) {
        this.startupReport = startupReport == null ? new StartupReport() : startupReport;
    }

    public RuntimeHealth getRuntimeHealth() {
        return runtimeHealth;
    }

    public void setRuntimeHealth(RuntimeHealth runtimeHealth) {
        this.runtimeHealth = runtimeHealth == null ? new RuntimeHealth() : runtimeHealth;
    }

    /**
     * 启动报告配置。
     */
    public static class StartupReport {

        /**
         * 追加到启动报告抬头的自定义标识（如版本号、构建号、机房），按声明顺序渲染，默认为空。
         *
         * <p>中文等非「小写字母/数字/短横线」的 key 必须写成 {@code "[中文]"}，否则宽松绑定会剥掉这些字符
         * 导致绑定失败。运行期才知道的值（hostname、Pod 名）改用 {@code ChaosStartupIdentifierContributor}
         * Bean，同名 key 以配置为准。值按与其他配置相同的规则脱敏。详见 docs/diagnostics.md。</p>
         */
        private Map<String, String> identifiers = new LinkedHashMap<>();

        /**
         * 启动报告的日志级别：INFO 或 DEBUG；设为 DEBUG 时只在开启 debug 日志后可见。
         */
        @NotNull(message = "chaos.diagnostics.startup-report.level must not be null")
        private ReportLevel level = ReportLevel.INFO;

        public Map<String, String> getIdentifiers() {
            return identifiers;
        }

        public void setIdentifiers(Map<String, String> identifiers) {
            this.identifiers = identifiers == null ? new LinkedHashMap<>() : new LinkedHashMap<>(identifiers);
        }

        public ReportLevel getLevel() {
            return level;
        }

        public void setLevel(ReportLevel level) {
            this.level = level == null ? ReportLevel.INFO : level;
        }
    }

    /**
     * 运行环境健康详情配置。
     */
    public static class RuntimeHealth {

        /**
         * 是否采集 YAML 最终生效配置、系统环境变量和 JVM 系统属性，默认开启。
         *
         * <p>这些明细不写入启动日志，只通过 Actuator 的 {@code chaosRuntime} 健康组件返回，且所有值
         * 在进入健康详情前统一脱敏。对运行环境信息披露有严格限制时可关闭；应用类型、实际端口和完整
         * 端点 URL 不受此开关影响。</p>
         */
        private boolean includeConfigurationDetails = true;

        public boolean isIncludeConfigurationDetails() {
            return includeConfigurationDetails;
        }

        public void setIncludeConfigurationDetails(boolean includeConfigurationDetails) {
            this.includeConfigurationDetails = includeConfigurationDetails;
        }
    }

    /**
     * 启动报告日志级别。
     */
    public enum ReportLevel {
        /**
         * INFO 级别，默认可见。
         */
        INFO,
        /**
         * DEBUG 级别，只在开启 debug 日志后可见。
         */
        DEBUG
    }
}
