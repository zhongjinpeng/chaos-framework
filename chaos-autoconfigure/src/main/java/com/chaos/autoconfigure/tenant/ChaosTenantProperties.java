package com.chaos.autoconfigure.tenant;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 租户治理配置属性。
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.tenant")
public class ChaosTenantProperties {

    /**
     * 是否启用租户治理自动装配。
     */
    private boolean enabled = true;

    /**
     * 租户状态未知、缺失或不可访问时是否拒绝请求。
     */
    private boolean failClosed = true;

    /**
     * 业务服务端（Servlet 或 WebFlux，网关除外）租户状态校验过滤器配置。
     */
    @Valid
    @NotNull(message = "chaos.tenant.filter must not be null")
    private Filter filter = new Filter();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isFailClosed() {
        return failClosed;
    }

    public void setFailClosed(boolean failClosed) {
        this.failClosed = failClosed;
    }

    public Filter getFilter() {
        return filter;
    }

    public void setFilter(Filter filter) {
        this.filter = filter == null ? new Filter() : filter;
    }

    /**
     * 租户状态校验过滤器配置，Servlet 与 WebFlux 业务服务共用（应用只会运行其中一种栈）。
     */
    public static class Filter {

        /**
         * 是否在业务服务中启用租户状态校验过滤器（Servlet 注册 {@code TenantAccessServletFilter}，
         * WebFlux 注册响应式过滤器；网关使用 {@code chaos.gateway.tenant.*}）。
         *
         * <p>默认关闭；启用前需要接入真实的 TenantStatusProvider，并确认租户 ID 来自认证结果。</p>
         */
        private boolean enabled = false;

        /**
         * 不校验租户的路径（Ant 风格），例如 {@code /actuator/**}、登录接口。
         */
        private List<String> excludePaths = new ArrayList<>(List.of("/actuator/**", "/error"));

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public List<String> getExcludePaths() {
            return excludePaths;
        }

        public void setExcludePaths(List<String> excludePaths) {
            this.excludePaths = excludePaths == null ? new ArrayList<>() : excludePaths;
        }
    }
}
