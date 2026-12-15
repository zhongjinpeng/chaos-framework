package com.chaos.process.saga;

import com.chaos.core.annotation.Beta;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Saga 实例状态存储端口。
 *
 * <p>多实例部署时，执行进程与恢复任务可能同时修改同一实例，实现必须以 {@link SagaInstance#version()}
 * 做乐观锁：只有版本匹配时才更新。框架提供 JDBC 实现 {@code com.chaos.process.jdbc.JdbcSagaStateRepository}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public interface SagaStateRepository {

    /**
     * 新增实例。
     *
     * @param instance 版本号为 0 的新实例
     */
    void insert(SagaInstance instance);

    /**
     * 按乐观锁更新实例。
     *
     * @param instance 新状态，版本号应为 {@code expectedVersion + 1}
     * @param expectedVersion 期望的当前版本号
     * @return 版本匹配并更新成功时返回 {@code true}
     */
    boolean update(SagaInstance instance, long expectedVersion);

    /**
     * 按 ID 查询实例。
     *
     * @param sagaId 实例 ID
     * @return 实例
     */
    Optional<SagaInstance> findById(String sagaId);

    /**
     * 查询需要恢复的实例：{@link SagaStatus#RUNNING} / {@link SagaStatus#COMPENSATING} 且长时间未更新，
     * 或 {@link SagaStatus#COMPENSATION_FAILED} 且失败次数未超过上限并长时间未更新。
     *
     * <p>{@link SagaStatus#COMPENSATING} 实例不按次数过滤：次数耗尽的实例由协调器转为
     * {@link SagaStatus#COMPENSATION_FAILED}，否则会永远停在 {@code COMPENSATING} 且无人处理。</p>
     *
     * @param staleBefore 最近更新时间早于该时刻的实例才会返回
     * @param maxAttempts 补偿失败次数上限
     * @param limit 最多返回条数
     * @return 待恢复实例，按更新时间升序
     */
    List<SagaInstance> findRecoverable(Instant staleBefore, int maxAttempts, int limit);

    /**
     * 按状态分页查询 Saga 实例（供运维排查 {@link SagaStatus#COMPENSATION_FAILED} 等异常实例）。
     *
     * @param status 状态
     * @param offset 起始偏移量
     * @param limit 单页条数上限
     * @return 实例列表
     */
    default List<SagaInstance> findByStatus(SagaStatus status, int offset, int limit) {
        return List.of();
    }

    /**
     * 分批清理早于指定时间的终态（{@link SagaStatus#COMPLETED}、{@link SagaStatus#COMPENSATED}）Saga 记录。
     *
     * @param before 删除 {@code updated_at} 早于该时刻的终态记录
     * @param limit 单批最大删除条数
     * @return 实际删除条数
     */
    default int deleteTerminalBefore(Instant before, int limit) {
        return 0;
    }
}
