package com.chaos.mybatis.id;

import com.baomidou.mybatisplus.core.incrementer.DefaultIdentifierGenerator;
import com.chaos.core.id.IdGenerator;
import com.chaos.core.id.SnowflakeNodeLease;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.Enumeration;
import java.util.Objects;

/**
 * 复用 MyBatis-Plus 雪花算法的主键生成器；同一实例同时服务应用调用（{@link #nextId()}）和 {@code ASSIGN_ID}。
 *
 * <p>节点组合必须在所有并行写入实例间唯一，有三种来源：</p>
 * <ul>
 *     <li>{@link #SnowflakeIdGenerator(SnowflakeNodeLease)}：由集中式存储分配并续期的租约（推荐，适合 K8s 多副本）；
 *     租约失效后拒绝发号。</li>
 *     <li>{@link #SnowflakeIdGenerator(long, long)}：显式配置，调用方负责保证每个实例不同。</li>
 *     <li>{@link #SnowflakeIdGenerator()}：按本机网卡/IP 推断，仅用于单实例开发，生产环境会被安全检查拒绝。</li>
 * </ul>
 *
 * <p>时钟回拨沿用 MyBatis-Plus 的等待/失败策略。线程安全。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class SnowflakeIdGenerator extends DefaultIdentifierGenerator implements IdGenerator, AutoCloseable {

    private final boolean autoAssignedNode;

    private final SnowflakeNodeLease lease;

    private volatile LeasedDelegate leasedDelegate;

    /**
     * 按本机网卡/IP 自动推断节点，仅用于单实例开发。生产环境应使用租约或显式指定节点。
     *
     * <p>直接枚举本地网卡地址而不调用 {@link InetAddress#getLocalHost()}，避免容器或离线环境下主机名无法通过
     * DNS 解析而触发数秒至数十秒的启动阻塞。</p>
     */
    public SnowflakeIdGenerator() {
        super(resolveLocalAddressWithoutDns());
        this.autoAssignedNode = true;
        this.lease = null;
    }

    /**
     * 使用显式节点创建生成器。
     *
     * @param workerId 0–31 的工作节点编号
     * @param datacenterId 0–31 的数据中心编号
     */
    public SnowflakeIdGenerator(long workerId, long datacenterId) {
        super(workerId, datacenterId);
        this.autoAssignedNode = false;
        this.lease = null;
    }

    /**
     * 使用节点租约创建生成器；每次发号前检查租约并在租约自愈切换槽位时自动刷新底层序列器。
     *
     * @param lease 已持有的节点租约，不能为空
     * @since 1.0.0
     */
    public SnowflakeIdGenerator(SnowflakeNodeLease lease) {
        super(Objects.requireNonNull(lease, "lease must not be null").workerId(), lease.datacenterId());
        this.autoAssignedNode = false;
        this.lease = lease;
        this.leasedDelegate = new LeasedDelegate(
                lease.workerId(),
                lease.datacenterId(),
                new DefaultIdentifierGenerator(lease.workerId(), lease.datacenterId()));
    }

    /**
     * 是否使用本机网卡/IP 自动推断工作节点（未显式指定节点，也没有租约）。
     *
     * @return 自动推断时返回 {@code true}
     */
    public boolean isAutoAssignedNode() {
        return autoAssignedNode;
    }

    /**
     * 是否使用集中式租约分配节点。
     *
     * @return 使用租约时返回 {@code true}
     * @since 1.0.0
     */
    public boolean isLeasedNode() {
        return lease != null;
    }

    /**
     * 当前节点健康状态（非租约模式恒为 {@code true}，租约模式反映租约是否有效）。
     *
     * @return 节点可安全发号时返回 {@code true}
     * @since 1.0.0
     */
    public boolean isLeaseHealthy() {
        return lease == null || lease.isValid();
    }

    /**
     * 生成下一个主键。
     *
     * @return 正的 64 位主键
     * @throws IllegalStateException 节点租约已失效时抛出
     */
    @Override
    public long nextId() {
        return nextId(null);
    }

    /**
     * MyBatis-Plus {@code ASSIGN_ID} 入口；与 {@link #nextId()} 共用租约检查与动态槽位切换。
     *
     * @param entity 实体对象，未使用
     * @return 正的 64 位主键
     * @throws IllegalStateException 节点租约已失效时抛出
     */
    @Override
    public Long nextId(Object entity) {
        if (lease != null) {
            if (!lease.isValid()) {
                throw new IllegalStateException("Snowflake node lease (worker=" + lease.workerId()
                        + ", datacenter=" + lease.datacenterId() + ") is no longer held; refusing to generate ids");
            }
            // 只读一次节点快照再拆分：租约自愈切换槽位时，分两次读可能拼出新旧槽位各一半的节点组合。
            long node = lease.nodeId();
            long w = node % 32;
            long d = node / 32;
            LeasedDelegate current = this.leasedDelegate;
            if (current == null || current.workerId() != w || current.datacenterId() != d) {
                synchronized (this) {
                    current = this.leasedDelegate;
                    if (current == null || current.workerId() != w || current.datacenterId() != d) {
                        current = new LeasedDelegate(w, d, new DefaultIdentifierGenerator(w, d));
                        this.leasedDelegate = current;
                    }
                }
            }
            return current.generator().nextId(entity);
        }
        return super.nextId(entity);
    }

    /**
     * 释放节点租约（如果有）；作为 Spring Bean 时由容器在关闭时调用。
     */
    @Override
    public void close() {
        if (lease != null) {
            lease.close();
        }
    }

    private static InetAddress resolveLocalAddressWithoutDns() {
        InetAddress fallback = null;
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface network = interfaces.nextElement();
                if (!network.isUp() || network.isLoopback() || network.isVirtual()) {
                    continue;
                }
                Enumeration<InetAddress> addresses = network.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress address = addresses.nextElement();
                    if (address.isLoopbackAddress()) {
                        continue;
                    }
                    if (address instanceof Inet4Address) {
                        return address;
                    }
                    if (fallback == null) {
                        fallback = address;
                    }
                }
            }
        } catch (SocketException ignored) {
            // 退回到本地回环地址
        }
        return fallback != null ? fallback : InetAddress.getLoopbackAddress();
    }

    private record LeasedDelegate(long workerId, long datacenterId, DefaultIdentifierGenerator generator) {
    }
}
