package com.chaos.security.api.token;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * 远程拉取（如 JWK Set）的节流状态机，与协议栈无关。
 *
 * <p>规则：距上次成功拉取不足最短间隔时直接复用上次结果；距上次失败不足最短间隔时直接失败；
 * 同一时刻的多个拉取合并为一次（in-flight 对象由调用方的协议栈决定，例如 Reactor 的 {@code Mono}）。
 * 网关与 WebFlux 资源服务各自用一层很薄的 {@code ExchangeFilterFunction} 适配本类，避免两份完全相同的实现。</p>
 *
 * @param <R> 拉取结果类型
 * @author Michael
 * @since 2.0.1
 */
public final class RemoteFetchThrottle<R> {

    /**
     * 默认最短拉取间隔，与 Nimbus 同步 JWK 源的默认限频一致。
     */
    public static final Duration DEFAULT_MIN_INTERVAL = Duration.ofSeconds(30);

    private final long minIntervalNanos;

    private final LongSupplier nanoClock;

    private volatile Fetched<R> lastSuccess;

    private volatile long lastFailureAt;

    private volatile boolean failedBefore;

    private Object inFlight;

    /**
     * 创建节流状态机。
     *
     * @param minInterval 最短拉取间隔
     * @param nanoClock 单调时钟（纳秒）
     */
    public RemoteFetchThrottle(Duration minInterval, LongSupplier nanoClock) {
        this.minIntervalNanos = Objects.requireNonNull(minInterval, "minInterval must not be null").toNanos();
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock must not be null");
    }

    /**
     * 最短间隔内成功拉取过时返回上次结果。
     *
     * @return 上次结果
     */
    public Optional<R> freshResult() {
        Fetched<R> success = lastSuccess;
        if (success != null && nanoClock.getAsLong() - success.fetchedAt() < minIntervalNanos) {
            return Optional.of(success.value());
        }
        return Optional.empty();
    }

    /**
     * 最短间隔内是否失败过（调用方应直接失败，不再访问远端）。
     *
     * @return 近期失败返回 {@code true}
     */
    public boolean failedRecently() {
        return failedBefore && nanoClock.getAsLong() - lastFailureAt < minIntervalNanos;
    }

    /**
     * 记录一次成功拉取。
     *
     * @param value 拉取结果
     */
    public void recordSuccess(R value) {
        lastSuccess = new Fetched<>(value, nanoClock.getAsLong());
        failedBefore = false;
    }

    /**
     * 记录一次失败拉取。
     */
    public void recordFailure() {
        lastFailureAt = nanoClock.getAsLong();
        failedBefore = true;
    }

    /**
     * 有拉取正在进行时返回同一个 in-flight 对象，否则用 {@code starter} 创建并登记。
     *
     * @param starter 创建 in-flight 对象（只在没有进行中的拉取时调用）
     * @param <F> in-flight 对象类型，调用方必须始终使用同一类型
     * @return in-flight 对象
     */
    @SuppressWarnings("unchecked")
    public synchronized <F> F joinOrStart(Supplier<F> starter) {
        if (inFlight == null) {
            inFlight = Objects.requireNonNull(starter.get(), "in-flight fetch must not be null");
        }
        return (F) inFlight;
    }

    /**
     * 拉取结束（成功、失败或取消）后清除 in-flight 登记。
     */
    public synchronized void clearInFlight() {
        inFlight = null;
    }

    private record Fetched<R>(R value, long fetchedAt) {
    }
}
