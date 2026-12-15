package com.chaos.core.idempotent;

import java.util.Objects;

/**
 * 带载荷指纹的幂等占位结果，由 {@link IdempotentRepository#acquire(String, java.time.Duration, String)} 返回。
 *
 * <p>占位与指纹比较在仓储内一次原子操作完成：占位被占用时，同时告知占用者的载荷指纹是否与本次一致，
 * 避免"先占位、后写指纹"之间的并发重复请求被误判为载荷不一致。</p>
 *
 * @param outcome 占位结果
 * @param ownerToken 持有者令牌，仅 {@link Outcome#ACQUIRED} 时非空，用于 {@link IdempotentRepository#release(String, String)}
 * @author Michael
 * @since 1.0.0
 */
public record IdempotentAcquisition(Outcome outcome, String ownerToken) {

    private static final IdempotentAcquisition DUPLICATE = new IdempotentAcquisition(Outcome.DUPLICATE, null);

    private static final IdempotentAcquisition PAYLOAD_MISMATCH =
            new IdempotentAcquisition(Outcome.PAYLOAD_MISMATCH, null);

    private static final IdempotentAcquisition UNVERIFIED = new IdempotentAcquisition(Outcome.UNVERIFIED, null);

    /**
     * 校验结果与令牌的一致性。
     */
    public IdempotentAcquisition {
        Objects.requireNonNull(outcome, "outcome must not be null");
        if (outcome == Outcome.ACQUIRED) {
            Objects.requireNonNull(ownerToken, "ownerToken must not be null when acquired");
        } else {
            ownerToken = null;
        }
    }

    /**
     * 占位成功。
     *
     * @param ownerToken 持有者令牌
     * @return 占位成功结果
     */
    public static IdempotentAcquisition acquired(String ownerToken) {
        return new IdempotentAcquisition(Outcome.ACQUIRED, ownerToken);
    }

    /**
     * 占位已被相同载荷（或未记录指纹）的请求持有。
     *
     * @return 重复请求结果
     */
    public static IdempotentAcquisition duplicate() {
        return DUPLICATE;
    }

    /**
     * 占位已被不同载荷的请求持有。
     *
     * @return 载荷不一致结果
     */
    public static IdempotentAcquisition payloadMismatch() {
        return PAYLOAD_MISMATCH;
    }

    /**
     * 占位已被持有，但仓储不支持原子指纹比较，调用方需自行校验载荷。
     *
     * @return 未校验指纹的占用结果
     */
    public static IdempotentAcquisition unverified() {
        return UNVERIFIED;
    }

    /**
     * 是否占位成功。
     *
     * @return 占位成功时返回 {@code true}
     */
    public boolean isAcquired() {
        return outcome == Outcome.ACQUIRED;
    }

    /**
     * 占位结果。
     */
    public enum Outcome {

        /**
         * 占位成功。
         */
        ACQUIRED,

        /**
         * 已被占用，占用者载荷指纹与本次一致，或占用者没有记录指纹。
         */
        DUPLICATE,

        /**
         * 已被占用，占用者载荷指纹与本次不同。
         */
        PAYLOAD_MISMATCH,

        /**
         * 已被占用，仓储未在同一原子操作中比较指纹（未覆盖带指纹占位方法的自定义仓储）。
         */
        UNVERIFIED
    }
}
