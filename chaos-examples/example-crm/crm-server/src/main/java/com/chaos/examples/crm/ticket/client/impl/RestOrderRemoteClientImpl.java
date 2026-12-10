package com.chaos.examples.crm.ticket.client.impl;

import com.chaos.examples.crm.ticket.client.OrderRemoteClient;
import com.chaos.examples.crm.ticket.client.dto.RemoteOrderDTO;
import com.chaos.examples.order.api.client.OrderHttpApi;
import java.util.Objects;

/**
 * 基于订单服务公开 {@code @HttpExchange} 契约 {@link OrderHttpApi}（{@code ServiceRestClients} 代理）的远程订单核验实现。
 *
 * <p>由 {@code example.order-client.type=http-exchange} 启用，装配见 {@code ticket.config.OrderClientConfiguration}。
 * 统一响应信封由 {@code ServiceRestClients} 拆包，下游错误码已翻译为业务异常。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RestOrderRemoteClientImpl implements OrderRemoteClient {

    private final OrderHttpApi orderHttpApi;

    public RestOrderRemoteClientImpl(OrderHttpApi orderHttpApi) {
        this.orderHttpApi = Objects.requireNonNull(orderHttpApi, "orderHttpApi must not be null");
    }

    @Override
    public RemoteOrderDTO getVerifiedOrder(String orderNo) {
        return RemoteOrderConverter.toRemoteOrder(orderHttpApi.getByOrderNo(orderNo));
    }
}
