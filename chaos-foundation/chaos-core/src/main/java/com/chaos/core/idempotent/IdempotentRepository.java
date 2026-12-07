package com.chaos.core.idempotent;

import java.time.Duration;
import java.util.Optional;

/**
 * 幂等 key 存储契约。
 *
 * <p>用于 HTTP 请求幂等（{@code @Idempotent}）与消息消费幂等：业务执行前占位，业务失败后释放占位允许重试，
 * 业务成功后保留占位直到过期，阻止重复执行。</p>
 *
 * <p>持有者语义：占位可能在业务执行期间因 TTL 过期而被其他请求重新获取。如果失败的请求随后按 key 直接删除，
 * 会误删别人的占位，让第三个重复请求穿透。因此推荐使用 {@link #acquire(String, Duration)} 获取持有者令牌，
 * 用 {@link #release(String, String)} 做"比较令牌后删除"。</p>
 *
 * <p>实现要求：</p>
 * <ul>
 *     <li>线程安全；集群部署时必须使用集中式存储（Redis 等），本地内存实现只适合开发和单机。</li>
 *     <li>{@code saveIfAbsent}/{@code acquire} 必须是原子的"不存在才写入"。</li>
 *     <li>支持持有者语义的实现应同时覆盖 {@code acquire} 与 {@code release}；只实现旧方法的实现仍然可用，
 *     但 {@code release} 会退化为不校验持有者的 {@link #remove(String)}。</li>
 * </ul>
 *
 * <p>实现示例：</p>
 * <pre>{@code
 * public Optional<String> acquire(String key, Duration ttl) {
 *     String token = UUID.randomUUID().toString();
 *     return redis.setIfAbsent(key, token, ttl) ? Optional.of(token) : Optional.empty();
 * }
 *
 * public void release(String key, String ownerToken) {
 *     // Lua: if GET(key) == token then DEL(key)
 *     redis.compareAndDelete(key, ownerToken);
 * }
 * }</pre>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface IdempotentRepository {

    /**
     * 仅当 key 不存在时保存。
     *
     * @param key 幂等 key
     * @param ttl key 有效期
     * @return 保存成功返回 {@code true}，已存在返回 {@code false}
     */
    boolean saveIfAbsent(String key, Duration ttl);

    /**
     * 无条件写入或覆盖幂等标记（例如消息成功消费后的完成标记），避免被过期的探测或旧占位阻挡。
     *
     * @param key 幂等 key，不能为空
     * @param ttl key 有效期，必须为正
     * @since 1.0.0
     */
    default void save(String key, Duration ttl) {
        remove(key);
        saveIfAbsent(key, ttl);
    }

    /**
     * 只读检查指定幂等 key 当前是否存在且未过期，绝不修改底层存储状态。
     *
     * @param key 幂等 key，不能为空
     * @return 存在且未过期时返回 {@code true}
     * @since 1.0.0
     */
    default boolean exists(String key) {
        Optional<String> probe = acquire(key, Duration.ofSeconds(5));
        if (probe.isEmpty()) {
            return true;
        }
        release(key, probe.get());
        return false;
    }

    /**
     * 删除幂等 key，用于业务失败后释放占位，允许调用方重试。
     *
     * <p>该方法不校验持有者，只适合确定自己仍持有占位的场景；业务失败释放请优先使用
     * {@link #release(String, String)}。</p>
     *
     * <p>默认实现为空操作只是为了兼容旧实现；任何支持失败重试的仓储（例如 Redis 实现）
     * 都必须覆盖该方法，否则 HTTP 请求失败或 MQ 消费失败后，在 TTL 内重试会被误判为重复请求。</p>
     *
     * @param key 幂等 key
     */
    default void remove(String key) {
    }

    /**
     * 原子占位并返回持有者令牌。
     *
     * <p>默认实现委托 {@link #saveIfAbsent(String, Duration)}，返回空字符串令牌（不支持持有者校验）。</p>
     *
     * @param key 幂等 key，不能为空
     * @param ttl 占位有效期，必须为正
     * @return 占位成功时返回持有者令牌；key 已被占用时返回 {@link Optional#empty()}
     * @since 1.0.0
     */
    default Optional<String> acquire(String key, Duration ttl) {
        return saveIfAbsent(key, ttl) ? Optional.of("") : Optional.empty();
    }

    /**
     * 仅当 key 仍由 {@code ownerToken} 持有时删除，用于业务失败后释放自己的占位。
     *
     * <p>占位已过期并被其他请求重新获取时不做任何操作，避免误删别人的占位。
     * 默认实现退化为 {@link #remove(String)}（兼容未实现持有者语义的旧实现）。</p>
     *
     * @param key 幂等 key
     * @param ownerToken {@link #acquire(String, Duration)} 返回的令牌
     * @since 1.0.0
     */
    default void release(String key, String ownerToken) {
        remove(key);
    }
}
