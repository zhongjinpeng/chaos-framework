package com.chaos.web.ratelimit;

import com.chaos.core.ratelimit.RateLimitFailurePolicy;
import com.chaos.core.ratelimit.RateLimitWindows;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.core.ratelimit.RateLimitContext;
import com.chaos.core.ratelimit.RateLimiter;
import com.chaos.web.config.ChaosWebProperties;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Web 限流拦截器。
 *
 * <p>支持底层限流存储故障时的 {@code failOpen} 容错开关并上报 {@link ChaosMeterNames#RATE_LIMIT_ERRORS}；
 * 拒绝请求时上报带 {@link ChaosMeterNames#TAG_DIMENSION}（{@code ip} / {@code user} / {@code tenant} / {@code custom}）的
 * {@link ChaosMeterNames#RATE_LIMIT_REJECTED} 指标。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RateLimitInterceptor implements HandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(RateLimitInterceptor.class);

    private final ChaosWebProperties properties;

    private final RateLimiter rateLimiter;

    private final RateLimitKeyResolver keyResolver;

    private final ChaosMetrics metrics;

    private final Map<String, Duration> windows = new ConcurrentHashMap<>();

    /**
     * 创建限流拦截器，不上报指标。
     *
     * @param properties Web 配置属性
     * @param rateLimiter 限流器
     * @param keyResolver 限流 key 解析器
     */
    public RateLimitInterceptor(
            ChaosWebProperties properties,
            RateLimiter rateLimiter,
            RateLimitKeyResolver keyResolver) {
        this(properties, rateLimiter, keyResolver, NoopChaosMetrics.instance());
    }

    /**
     * 创建限流拦截器。
     *
     * @param properties Web 配置属性
     * @param rateLimiter 限流器
     * @param keyResolver 限流 key 解析器
     * @param metrics 治理指标上报端口，{@code null} 时不上报
     */
    public RateLimitInterceptor(
            ChaosWebProperties properties,
            RateLimiter rateLimiter,
            RateLimitKeyResolver keyResolver,
            ChaosMetrics metrics) {
        this.properties = properties;
        this.rateLimiter = rateLimiter;
        this.keyResolver = keyResolver;
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
    }

    /**
     * 在 Controller 方法执行前完成限流判断。
     */
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // 异步接口完成后会以 ASYNC 再派发并再次进入 preHandle；此时业务已执行，不能再计数或返回 429。
        if (DispatcherType.ASYNC.equals(request.getDispatcherType())) {
            return true;
        }
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }
        RateLimit annotation = resolveAnnotation(handlerMethod);
        if (annotation == null
                && properties.getRateLimit().getMode() == ChaosWebProperties.RateLimitMode.ANNOTATION_ONLY) {
            return true;
        }
        int defaultPermits = properties.getRateLimit().getDefaultPermitsPerSecond();
        int permits = annotation == null
                ? defaultPermits
                : RateLimitWindows.effectivePermits(annotation.permits(), annotation.permitsPerSecond(), defaultPermits);
        Duration window = annotation == null ? RateLimitContext.DEFAULT_WINDOW : window(annotation);
        String key = keyResolver.resolve(request, handlerMethod);
        String dimension = resolveDimension(request, handlerMethod, annotation);
        boolean allowed;
        try {
            allowed = rateLimiter.tryAcquire(RateLimitContext.perWindow(key, permits, window));
        } catch (RuntimeException ex) {
            // 全局默认拒绝：限流存储不可用时放行，等于把 Redis 打挂就能关掉防刷。只读接口可用 onError = ALLOW 单独放行。
            RateLimitFailurePolicy policy = annotation == null ? RateLimitFailurePolicy.DEFAULT : annotation.onError();
            boolean failOpen = policy.failOpen(properties.getRateLimit().isFailOpen());
            log.warn("Rate limiter unavailable for key={}, failOpen={}, exceptionType={}",
                    key, failOpen, ex.getClass().getName());
            metrics.increment(
                    ChaosMeterNames.RATE_LIMIT_ERRORS,
                    ChaosMeterNames.TAG_SOURCE, "web",
                    ChaosMeterNames.TAG_OUTCOME, failOpen ? "fail-open" : "fail-closed");
            allowed = failOpen;
        }
        if (!allowed) {
            metrics.increment(
                    ChaosMeterNames.RATE_LIMIT_REJECTED,
                    ChaosMeterNames.TAG_SOURCE, "web",
                    ChaosMeterNames.TAG_DIMENSION, dimension);
            throw new BizException(CommonErrorCode.TOO_MANY_REQUESTS);
        }
        return true;
    }

    private Duration window(RateLimit annotation) {
        String text = annotation.window();
        if (text.isBlank()) {
            return RateLimitContext.DEFAULT_WINDOW;
        }
        return windows.computeIfAbsent(text, RateLimitWindows::parse);
    }

    private String resolveDimension(HttpServletRequest request, HandlerMethod handlerMethod, RateLimit annotation) {
        if (!(keyResolver instanceof DefaultRateLimitKeyResolver)) {
            String customDim = keyResolver.dimension(request, handlerMethod);
            return (customDim == null || customDim.isBlank()) ? "custom" : customDim;
        }
        if (annotation != null && annotation.dimension() != RateLimit.Dimension.AUTO) {
            return switch (annotation.dimension()) {
                case IP -> "ip";
                case USER -> "user";
                case TENANT -> "tenant";
                case AUTO -> keyResolver.dimension(request, handlerMethod);
            };
        }
        return keyResolver.dimension(request, handlerMethod);
    }

    /**
     * 优先读取方法级限流注解，其次读取类级限流注解。
     */
    private RateLimit resolveAnnotation(HandlerMethod handlerMethod) {
        RateLimit method = handlerMethod.getMethodAnnotation(RateLimit.class);
        return method == null ? handlerMethod.getBeanType().getAnnotation(RateLimit.class) : method;
    }
}
