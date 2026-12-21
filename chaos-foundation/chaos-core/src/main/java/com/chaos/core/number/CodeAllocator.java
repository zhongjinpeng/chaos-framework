package com.chaos.core.number;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * 业务编码分配工具：按流水生成候选编码，并跳过已被历史手工编码占用的号段。
 *
 * <p>只负责推进流水与查重重试，不决定编码格式，也不定义冲突时的业务错误码；调用方负责把空结果转换为各自的业务异常。
 * 分配次数必须有限，避免号段耗尽时无限循环。</p>
 *
 * @author Michael
 * @since 4.3.0
 */
public final class CodeAllocator {

    private CodeAllocator() {
    }

    /**
     * 生成一个当前未被占用的业务编码。
     *
     * @param nextSequence 调用方提供的取号动作，用于在业务事务中分配递增流水号
     * @param maxAttempts 最大尝试次数，必须为正数
     * @param formatter 将流水号格式化为业务编码的函数
     * @param exists 判断候选编码是否已被占用的谓词
     * @return 未被占用的编码；尝试次数用尽时返回 {@link Optional#empty()}
     * @throws IllegalArgumentException 最大尝试次数非正数时抛出
     */
    public static Optional<String> allocate(
            LongSupplier nextSequence,
            int maxAttempts,
            Function<Long, String> formatter,
            Predicate<String> exists) {
        Objects.requireNonNull(nextSequence, "nextSequence must not be null");
        Objects.requireNonNull(formatter, "formatter must not be null");
        Objects.requireNonNull(exists, "exists must not be null");
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("编码分配次数必须为正数");
        }
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            String candidate = formatter.apply(nextSequence.getAsLong());
            if (!exists.test(candidate)) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }
}
