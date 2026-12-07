package com.chaos.autoconfigure.cloud.loadbalancer;

import com.chaos.trace.loadbalancer.GrayTagServiceInstanceListSupplier;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Spring Cloud LoadBalancer 灰度流量路由配置。
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.cloud.gray")
public class ChaosGrayLoadBalancerProperties {

    /**
     * 是否启用基于 {@code X-Gray-Tag} 请求头与请求上下文的灰度实例优先负载均衡。
     */
    private boolean enabled = true;

    /**
     * 服务注册实例元数据中标识灰度版本的键名。为空时自动沿用 {@code NacosConventions#grayMetadataKey()} 或默认值 {@code chaos.gray}。
     */
    private String metadataKey = GrayTagServiceInstanceListSupplier.DEFAULT_GRAY_METADATA_KEY;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getMetadataKey() {
        return metadataKey;
    }

    public void setMetadataKey(String metadataKey) {
        this.metadataKey = metadataKey == null || metadataKey.isBlank()
                ? GrayTagServiceInstanceListSupplier.DEFAULT_GRAY_METADATA_KEY
                : metadataKey.trim();
    }
}
