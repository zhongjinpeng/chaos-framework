package com.chaos.examples.crm.ticket.client.impl;

import com.chaos.examples.crm.ticket.client.OrderRemoteClient;
import com.chaos.examples.crm.ticket.client.dto.RemoteOrderDTO;
import com.chaos.examples.order.api.client.OrderApiClient;
import java.util.Objects;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 基于 {@link OrderApiClient}（OpenFeign）的远程订单核验实现。
 *
 * <p>默认实现：{@code example.order-client.type=feign} 或未配置时启用。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Component
@ConditionalOnProperty(name = "example.order-client.type", havingValue = "feign", matchIfMissing = true)
public class FeignOrderRemoteClientImpl implements OrderRemoteClient {

    private final OrderApiClient orderApiClient;

    public FeignOrderRemoteClientImpl(OrderApiClient orderApiClient) {
        this.orderApiClient = Objects.requireNonNull(orderApiClient, "orderApiClient must not be null");
    }

    @Override
    public RemoteOrderDTO getVerifiedOrder(String orderNo) {
        return RemoteOrderConverter.toRemoteOrder(orderApiClient.getByOrderNo(orderNo));
    }
}
