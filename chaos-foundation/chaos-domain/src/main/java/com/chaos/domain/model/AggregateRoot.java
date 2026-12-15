package com.chaos.domain.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * DDD 聚合根基类。
 *
 * <p>聚合根作为事务一致性与业务不变量的边界，负责维护自身产生的 {@link DomainEvent} 与可选乐观锁版本号。
 * 应用服务在持久化聚合后可通过 {@link #pullDomainEvents()} 原子拉取并清空待发布领域事件。</p>
 *
 * @param <ID> 聚合根唯一标识类型
 * @author Michael
 * @since 1.0.0
 */
public abstract class AggregateRoot<ID> extends Entity<ID> {

    private final List<DomainEvent> domainEvents = new ArrayList<>();

    private Long version;

    /**
     * 注册聚合内产生的领域事件。
     *
     * @param event 领域事件，不能为空
     */
    protected void registerEvent(DomainEvent event) {
        domainEvents.add(Objects.requireNonNull(event, "domain event must not be null"));
    }

    /**
     * 返回当前聚合尚未发布的领域事件只读视图。
     *
     * @return 不可变领域事件列表
     */
    public List<DomainEvent> domainEvents() {
        return Collections.unmodifiableList(domainEvents);
    }

    /**
     * 原子拉取当前待发布的全部领域事件并清空内部缓冲区，防止重复发布。
     *
     * @return 本次拉取的不可变领域事件列表
     */
    public List<DomainEvent> pullDomainEvents() {
        if (domainEvents.isEmpty()) {
            return List.of();
        }
        List<DomainEvent> snapshot = List.copyOf(domainEvents);
        domainEvents.clear();
        return snapshot;
    }

    /**
     * 清理已发布的领域事件。
     */
    public void clearDomainEvents() {
        domainEvents.clear();
    }

    /**
     * 返回聚合根当前乐观锁版本号（新创建尚未持久化时可为 {@code null}）。
     *
     * @return 乐观锁版本号
     */
    public Long version() {
        return version;
    }

    /**
     * 由仓储实现回填或更新聚合根乐观锁版本号。
     *
     * <p>仅供基础设施层（仓储、PO 转换器）在加载或保存后调用，领域与应用代码不应修改版本号。
     * 保持 {@code public} 是因为仓储实现位于其他包（{@code chaos-codegen} 生成的仓储与示例工程都直接调用）。</p>
     *
     * @param version 版本号
     */
    public void assignVersion(Long version) {
        this.version = version;
    }
}
