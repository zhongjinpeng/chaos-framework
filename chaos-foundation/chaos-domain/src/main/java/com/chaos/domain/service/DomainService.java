package com.chaos.domain.service;

/**
 * DDD 领域服务（Domain Service）标记契约。
 *
 * <p>当某项核心业务规则跨越多个聚合根或依赖外部领域策略端口、不适合强行归属到单一实体时，
 * 应封装为无状态的领域服务，与负责事务编排和 DTO 转换的应用服务（Application Service）严格区分。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface DomainService {
}
