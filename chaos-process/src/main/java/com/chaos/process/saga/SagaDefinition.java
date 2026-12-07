package com.chaos.process.saga;

import com.chaos.core.annotation.Beta;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * 可持久化、可恢复的 Saga 定义。
 *
 * <p>注册为 Spring Bean 后，{@link SagaCoordinator} 在进程重启后仍能按名称找到步骤并补偿未完成的实例。
 * 步骤必须是无状态的：执行所需与产生的数据都放在上下文里，上下文在每一步成功后编码保存。</p>
 *
 * @param name Saga 名称，全局唯一，保存在实例中；改名会导致旧实例无法恢复
 * @param steps 有序步骤；名称必须唯一且不含逗号
 * @param contextEncoder 上下文编码函数，通常为 JSON 序列化
 * @param contextDecoder 上下文解码函数
 * @param <C> 上下文类型
 * @author Michael
 * @since 1.0.0
 */
@Beta
public record SagaDefinition<C>(
        String name,
        List<SagaStep<C>> steps,
        Function<C, String> contextEncoder,
        Function<String, C> contextDecoder
) {

    /**
     * 校验定义。
     */
    public SagaDefinition {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("saga name must not be blank");
        }
        Objects.requireNonNull(steps, "steps must not be null");
        if (steps.isEmpty()) {
            throw new IllegalArgumentException("steps must not be empty");
        }
        steps = List.copyOf(steps);
        Set<String> names = new HashSet<>();
        for (SagaStep<C> step : steps) {
            String stepName = step.name();
            if (stepName == null || stepName.isBlank() || stepName.contains(",")) {
                throw new IllegalArgumentException("step name must not be blank or contain ',': " + stepName);
            }
            if (!names.add(stepName)) {
                throw new IllegalArgumentException("duplicate step name in saga " + name + ": " + stepName);
            }
        }
        Objects.requireNonNull(contextEncoder, "contextEncoder must not be null");
        Objects.requireNonNull(contextDecoder, "contextDecoder must not be null");
    }

    /**
     * 按名称查找步骤。
     *
     * @param stepName 步骤名称
     * @return 步骤；不存在时返回 {@code null}
     */
    SagaStep<C> step(String stepName) {
        for (SagaStep<C> step : steps) {
            if (step.name().equals(stepName)) {
                return step;
            }
        }
        return null;
    }
}
