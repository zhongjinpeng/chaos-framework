package com.chaos.examples.crm.ticket.client.impl;

import com.chaos.core.exception.BizException;
import com.chaos.examples.crm.ticket.client.OrderRemoteClient;
import com.chaos.examples.order.api.client.OrderApiClient;
import com.chaos.examples.order.api.dto.OrderDTO;
import com.chaos.examples.order.api.error.OrderErrorCode;
import java.util.Objects;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * 基于 {@link OrderApiClient}（OpenFeign）的远程订单核验实现。
 *
 * @author Michael
 * @since 1.0.0
 */
@Primary
@Component
public class FeignOrderRemoteClientImpl implements OrderRemoteClient {

    private final OrderApiClient orderApiClient;

    public FeignOrderRemoteClientImpl(OrderApiClient orderApiClient) {
        this.orderApiClient = Objects.requireNonNull(orderApiClient, "orderApiClient must not be null");
    }

    @Override
    public OrderDTO getVerifiedOrder(String orderNo) {
        OrderDTO order = orderApiClient.getByOrderNo(orderNo);
        if (order == null) {
            throw new BizException(OrderErrorCode.ORDER_NOT_FOUND);
        }
        return order;
    }
}
