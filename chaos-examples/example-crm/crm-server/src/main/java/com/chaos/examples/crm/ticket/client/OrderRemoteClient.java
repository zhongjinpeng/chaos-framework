package com.chaos.examples.crm.ticket.client;

import com.chaos.examples.order.api.dto.OrderDTO;

/**
 * 远程订单查询客户端包装接口（LAYERED 架构 {@code client} 层）。
 *
 * <p>在传统四层架构中，建议将外部微服务的 Feign / HTTP 调用统一收敛在 {@code client} 包下，
 * 完成空值校验、异常语义转换与超时降级兜底，避免远程调用细节散落在业务 {@code ServiceImpl} 中。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface OrderRemoteClient {

    /**
     * 按订单编号查询外部订单服务的订单信息，核验订单存在。
     *
     * <p>实现只负责远程调用与响应防腐转换；订单状态相关的业务规则（如已取消订单不可建售后）由调用方服务层判定，
     * 保证 Feign 与 RestClient 两种实现行为一致。</p>
     *
     * @param orderNo 订单编号
     * @return 存在的订单 DTO
     * @throws com.chaos.core.exception.BizException 订单不存在或远程服务无有效响应时抛出
     */
    OrderDTO getVerifiedOrder(String orderNo);
}
