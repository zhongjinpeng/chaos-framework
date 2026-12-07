package com.chaos.examples.mall.checkout.infrastructure.client.adapter;

import com.chaos.examples.mall.checkout.application.port.OrderRemotePort;
import com.chaos.examples.mall.checkout.application.port.dto.RemoteOrderDTO;
import com.chaos.examples.order.api.client.OrderApiClient;
import com.chaos.examples.order.api.dto.OrderDTO;
import com.chaos.examples.order.api.request.CreateOrderApiRequest;
import java.math.BigDecimal;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * 基于外部订单服务公开契约 {@link OrderApiClient}（{@code example-order-api}）的 OpenFeign 防腐层适配器。
 *
 * @author Michael
 * @since 1.0.0
 */
@Primary
@Component
public class FeignOrderRemoteAdapter implements OrderRemotePort {

    private final OrderApiClient orderApiClient;

    public FeignOrderRemoteAdapter(OrderApiClient orderApiClient) {
        this.orderApiClient = orderApiClient;
    }

    @Override
    public RemoteOrderDTO createRemoteOrder(String orderNo, String buyerId, BigDecimal payableAmount) {
        OrderDTO dto = orderApiClient.createOrder(new CreateOrderApiRequest(orderNo, buyerId, payableAmount));
        return new RemoteOrderDTO(dto.id(), dto.orderNo(), dto.amount(), dto.status());
    }
}
