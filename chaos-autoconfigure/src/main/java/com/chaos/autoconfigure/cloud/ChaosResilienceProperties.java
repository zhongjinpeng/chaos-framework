package com.chaos.autoconfigure.cloud;

import com.chaos.core.resilience.ResiliencePolicy;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 出站调用熔断、并发舱壁与超时预算的统一默认值（{@code chaos.resilience.*}）。
 *
 * <p>OpenFeign、{@code ServiceHttpClients}、WebFlux {@code WebClient} 与网关路由共用这一套默认值：
 * 按目标服务覆盖用 {@code chaos.resilience.services.<服务名>.*}，网关按路由覆盖用
 * {@code chaos.gateway.resilience.rules.<路由 ID>.*}。</p>
 *
 * @author Michael
 * @since 2.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.resilience")
public class ChaosResilienceProperties {


    /**
     * 是否为出站调用（OpenFeign、{@code ServiceHttpClients}、WebFlux {@code WebClient}）与网关路由启用熔断及舱壁保护，默认开启。
     */
    private boolean enabled = true;

    /**
     * 触发断路器打开的失败率百分比阈值（1..100）。
     */
    @Min(value = 1, message = "chaos.resilience.failure-rate-threshold-pct must be >= 1")
    @Max(value = 100, message = "chaos.resilience.failure-rate-threshold-pct must be <= 100")
    private int failureRateThresholdPct = 50;

    /**
     * 滑动统计窗口大小（按最近请求次数统计）。
     */
    @Min(value = 1, message = "chaos.resilience.sliding-window-size must be >= 1")
    private int slidingWindowSize = 20;

    /**
     * 计算失败率前至少需要的调用样本数。
     */
    @Min(value = 1, message = "chaos.resilience.minimum-number-of-calls must be >= 1")
    private int minimumNumberOfCalls = 10;

    /**
     * 断路器处于 OPEN 状态后的冷却等待时间。
     */
    @NotNull(message = "chaos.resilience.wait-duration-in-open-state must not be null")
    private Duration waitDurationInOpenState = Duration.ofSeconds(15);

    /**
     * 半开探测期允许放行的请求次数。
     */
    @Min(value = 1, message = "chaos.resilience.permitted-number-of-calls-in-half-open-state must be >= 1")
    private int permittedNumberOfCallsInHalfOpenState = 5;

    /**
     * 单目标服务并发舱壁上限；0 表示不限制并发。
     */
    @Min(value = 0, message = "chaos.resilience.max-concurrent-calls must be >= 0")
    private int maxConcurrentCalls = 0;

    /**
     * 单次下游调用额外超时预算；留空表示沿用底层 HTTP 客户端超时设置。
     */
    private Duration callTimeout;

    /**
     * 按目标服务名（Feign 客户端名或 {@code host[:port]}）覆盖弹性策略。
     */
    @Valid
    @NotNull(message = "chaos.resilience.services must not be null")
    private Map<String, ServiceResilienceRule> services = new LinkedHashMap<>();

    /**
     * 转换为内核默认弹性策略对象。
     */
    public ResiliencePolicy toPolicy() {
        return new ResiliencePolicy(
                failureRateThresholdPct,
                slidingWindowSize,
                minimumNumberOfCalls,
                waitDurationInOpenState,
                permittedNumberOfCallsInHalfOpenState,
                maxConcurrentCalls,
                callTimeout);
    }

    /**
     * 将按目标服务名配置的覆盖规则转换为策略映射。
     */
    public Map<String, ResiliencePolicy> toPolicyOverrides() {
        Map<String, ResiliencePolicy> result = new LinkedHashMap<>();
        services.forEach((serviceName, rule) -> {
            if (serviceName != null && !serviceName.isBlank() && rule != null) {
                result.put(serviceName.trim(), rule.toPolicy(this));
            }
        });
        return result;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getFailureRateThresholdPct() {
        return failureRateThresholdPct;
    }

    public void setFailureRateThresholdPct(int failureRateThresholdPct) {
        this.failureRateThresholdPct = failureRateThresholdPct;
    }

    public int getSlidingWindowSize() {
        return slidingWindowSize;
    }

    public void setSlidingWindowSize(int slidingWindowSize) {
        this.slidingWindowSize = slidingWindowSize;
    }

    public int getMinimumNumberOfCalls() {
        return minimumNumberOfCalls;
    }

    public void setMinimumNumberOfCalls(int minimumNumberOfCalls) {
        this.minimumNumberOfCalls = minimumNumberOfCalls;
    }

    public Duration getWaitDurationInOpenState() {
        return waitDurationInOpenState;
    }

    public void setWaitDurationInOpenState(Duration waitDurationInOpenState) {
        this.waitDurationInOpenState = waitDurationInOpenState == null
                ? Duration.ofSeconds(15)
                : waitDurationInOpenState;
    }

    public int getPermittedNumberOfCallsInHalfOpenState() {
        return permittedNumberOfCallsInHalfOpenState;
    }

    public void setPermittedNumberOfCallsInHalfOpenState(int permittedNumberOfCallsInHalfOpenState) {
        this.permittedNumberOfCallsInHalfOpenState = permittedNumberOfCallsInHalfOpenState;
    }

    public int getMaxConcurrentCalls() {
        return maxConcurrentCalls;
    }

    public void setMaxConcurrentCalls(int maxConcurrentCalls) {
        this.maxConcurrentCalls = maxConcurrentCalls;
    }

    public Duration getCallTimeout() {
        return callTimeout;
    }

    public void setCallTimeout(Duration callTimeout) {
        this.callTimeout = callTimeout;
    }

    public Map<String, ServiceResilienceRule> getServices() {
        return services;
    }

    public void setServices(Map<String, ServiceResilienceRule> services) {
        this.services = services == null ? new LinkedHashMap<>() : new LinkedHashMap<>(services);
    }

    /**
     * 按目标服务名覆盖熔断、并发舱壁与超时预算配置。未显式指定的字段继承全局 {@code chaos.resilience} 默认值。
     */
    public static class ServiceResilienceRule {

        @Min(value = 1, message = "chaos.resilience.services.failure-rate-threshold-pct must be >= 1")
        @Max(value = 100, message = "chaos.resilience.services.failure-rate-threshold-pct must be <= 100")
        private Integer failureRateThresholdPct;

        @Min(value = 1, message = "chaos.resilience.services.sliding-window-size must be >= 1")
        private Integer slidingWindowSize;

        @Min(value = 1, message = "chaos.resilience.services.minimum-number-of-calls must be >= 1")
        private Integer minimumNumberOfCalls;

        private Duration waitDurationInOpenState;

        @Min(value = 1, message = "chaos.resilience.services.permitted-number-of-calls-in-half-open-state must be >= 1")
        private Integer permittedNumberOfCallsInHalfOpenState;

        @Min(value = 0, message = "chaos.resilience.services.max-concurrent-calls must be >= 0")
        private Integer maxConcurrentCalls;

        private Duration callTimeout;

        ResiliencePolicy toPolicy(ChaosResilienceProperties defaults) {
            return new ResiliencePolicy(
                    failureRateThresholdPct != null ? failureRateThresholdPct : defaults.getFailureRateThresholdPct(),
                    slidingWindowSize != null ? slidingWindowSize : defaults.getSlidingWindowSize(),
                    minimumNumberOfCalls != null ? minimumNumberOfCalls : defaults.getMinimumNumberOfCalls(),
                    waitDurationInOpenState != null ? waitDurationInOpenState : defaults.getWaitDurationInOpenState(),
                    permittedNumberOfCallsInHalfOpenState != null
                            ? permittedNumberOfCallsInHalfOpenState
                            : defaults.getPermittedNumberOfCallsInHalfOpenState(),
                    maxConcurrentCalls != null ? maxConcurrentCalls : defaults.getMaxConcurrentCalls(),
                    callTimeout != null ? callTimeout : defaults.getCallTimeout());
        }

        public Integer getFailureRateThresholdPct() {
            return failureRateThresholdPct;
        }

        public void setFailureRateThresholdPct(Integer failureRateThresholdPct) {
            this.failureRateThresholdPct = failureRateThresholdPct;
        }

        public Integer getSlidingWindowSize() {
            return slidingWindowSize;
        }

        public void setSlidingWindowSize(Integer slidingWindowSize) {
            this.slidingWindowSize = slidingWindowSize;
        }

        public Integer getMinimumNumberOfCalls() {
            return minimumNumberOfCalls;
        }

        public void setMinimumNumberOfCalls(Integer minimumNumberOfCalls) {
            this.minimumNumberOfCalls = minimumNumberOfCalls;
        }

        public Duration getWaitDurationInOpenState() {
            return waitDurationInOpenState;
        }

        public void setWaitDurationInOpenState(Duration waitDurationInOpenState) {
            this.waitDurationInOpenState = waitDurationInOpenState;
        }

        public Integer getPermittedNumberOfCallsInHalfOpenState() {
            return permittedNumberOfCallsInHalfOpenState;
        }

        public void setPermittedNumberOfCallsInHalfOpenState(Integer permittedNumberOfCallsInHalfOpenState) {
            this.permittedNumberOfCallsInHalfOpenState = permittedNumberOfCallsInHalfOpenState;
        }

        public Integer getMaxConcurrentCalls() {
            return maxConcurrentCalls;
        }

        public void setMaxConcurrentCalls(Integer maxConcurrentCalls) {
            this.maxConcurrentCalls = maxConcurrentCalls;
        }

        public Duration getCallTimeout() {
            return callTimeout;
        }

        public void setCallTimeout(Duration callTimeout) {
            this.callTimeout = callTimeout;
        }
    }
}
