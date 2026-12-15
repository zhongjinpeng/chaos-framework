package com.chaos.core.id;

/**
 * 雪花算法节点分配器 SPI。
 *
 * <p>为每个应用实例分配一个在并行实例间唯一的 {@code (workerId, datacenterId)} 组合，共 1024 个槽位。
 * 框架在 chaos-redis 中提供基于 Redis 租约的实现；也可以基于数据库、ZooKeeper 或 K8s StatefulSet 序号自行实现。</p>
 *
 * <p>实现示例（StatefulSet 序号）：</p>
 * <pre>{@code
 * public SnowflakeNodeLease allocate() {
 *     int ordinal = Integer.parseInt(System.getenv("HOSTNAME").replaceAll(".*-", ""));
 *     return new FixedLease(ordinal % 32, ordinal / 32);  // isValid() 恒为 true
 * }
 * }</pre>
 *
 * @author Michael
 * @since 1.0.0
 */
@FunctionalInterface
public interface SnowflakeNodeAllocator {

    /**
     * 分配一个节点租约。
     *
     * @return 已持有的租约
     * @throws IllegalStateException 所有槽位都被占用或存储不可用时抛出
     */
    SnowflakeNodeLease allocate();
}
