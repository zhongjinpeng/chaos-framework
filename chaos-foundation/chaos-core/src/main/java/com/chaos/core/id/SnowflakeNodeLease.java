package com.chaos.core.id;

/**
 * 雪花算法节点（workerId + datacenterId）的租约。
 *
 * <p>雪花 ID 的唯一性依赖"同一时刻每个写入实例的节点组合不同"。K8s 多副本共用同一份配置时，静态配置的节点
 * 会在所有副本上相同，导致同一毫秒内生成重复主键。租约由集中式存储（例如 Redis）分配，实例存活期间续期，
 * 实例下线后释放，保证并行实例的节点互不相同。</p>
 *
 * <p>实现约束：</p>
 * <ul>
 *     <li>{@link #isValid()} 必须线程安全且足够轻量，ID 生成器每次生成前都会调用。</li>
 *     <li>续期失败（例如租约已被其他实例接管）后必须返回 {@code false}，生成器随之拒绝继续发号，
 *     宁可失败也不能生成可能重复的 ID。</li>
 *     <li>{@link #close()} 应释放租约并停止续期，可重复调用。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface SnowflakeNodeLease extends AutoCloseable {

    /**
     * 工作节点编号，取值 0~31。
     *
     * @return workerId
     */
    long workerId();

    /**
     * 数据中心编号，取值 0~31。
     *
     * @return datacenterId
     */
    long datacenterId();

    /**
     * 节点组合的不可变快照：{@code datacenterId * 32 + workerId}，取值 0~1023。
     *
     * <p>租约自愈时可能切换到另一个槽位。分两次调用 {@link #workerId()} 与 {@link #datacenterId()} 可能分别读到新旧
     * 槽位，拼出一个不属于本实例的节点组合；发号方应只调用本方法一次再拆分。会切换槽位的实现必须覆盖本方法，
     * 从单个原子字段返回。</p>
     *
     * @return 节点组合编号
     * @since 4.4.0
     */
    default long nodeId() {
        return datacenterId() * 32 + workerId();
    }

    /**
     * 租约当前是否仍由本实例持有。
     *
     * @return 持有中返回 {@code true}
     */
    boolean isValid();

    /**
     * 释放租约并停止续期。
     */
    @Override
    void close();
}
