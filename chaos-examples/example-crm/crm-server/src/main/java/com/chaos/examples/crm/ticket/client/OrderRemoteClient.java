package com.chaos.examples.crm.ticket.client;

import com.chaos.examples.crm.ticket.client.dto.RemoteOrderDTO;

/**
 * 远程订单查询客户端包装接口（LAYERED 架构 {@code client} 层，兼作防腐层端口）。
 *
 * <p>在传统四层架构中，建议将外部微服务的 Feign / HTTP 调用统一收敛在 {@code client} 包下，
 * 完成空值校验、异常语义转换与超时降级兜底，避免远程调用细节散落在业务 {@code ServiceImpl} 中。
 * 接口只暴露 CRM 自有模型 {@link RemoteOrderDTO}，订单服务契约类型只允许出现在 {@code client.impl} 中。</p>
 *
 * <p>实现由 {@code example.order-client.type} 选择：{@code feign}（默认）为 {@code FeignOrderRemoteClientImpl}，
 * {@code http-exchange} 为 {@code RestOrderRemoteClientImpl}（装配见 {@code ticket.config.OrderClientConfiguration}）。</p>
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
     * @return 存在的订单
     * @throws com.chaos.core.exception.BizException 订单不存在或远程服务无有效响应时抛出
     */
    RemoteOrderDTO getVerifiedOrder(String orderNo);
}
