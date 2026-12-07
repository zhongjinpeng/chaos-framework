package com.chaos.examples.mall.checkout.infrastructure.client.adapter;

import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.result.DefaultApiResult;
import com.chaos.examples.mall.checkout.application.port.OrderRemotePort;
import com.chaos.examples.mall.checkout.application.port.dto.RemoteOrderDTO;
import com.chaos.examples.mall.checkout.infrastructure.client.http.OrderHttpExchangeClient;
import com.chaos.examples.order.api.dto.OrderDTO;
import com.chaos.examples.order.api.request.CreateOrderApiRequest;
import java.math.BigDecimal;
import java.util.Objects;

/**
 * 基于 {@link OrderHttpExchangeClient}（{@code ServiceRestClients}）的远程订单防腐层适配器。
 *
 * @author Michael
 * @since 1.0.0
 */
public class RestClientOrderRemoteAdapter implements OrderRemotePort {

    private final OrderHttpExchangeClient orderHttpExchangeClient;

    public RestClientOrderRemoteAdapter(OrderHttpExchangeClient orderHttpExchangeClient) {
        this.orderHttpExchangeClient = Objects.requireNonNull(orderHttpExchangeClient, "exchangeClient must not be null");
    }

    @Override
    public RemoteOrderDTO createRemoteOrder(String orderNo, String buyerId, BigDecimal payableAmount) {
        DefaultApiResult<OrderDTO> envelope = orderHttpExchangeClient.createOrder(
                new CreateOrderApiRequest(orderNo, buyerId, payableAmount));
        if (envelope == null || !envelope.isSuccess() || envelope.data() == null) {
            String msg = envelope == null ? "远程订单服务无响应" : envelope.message();
            throw new BizException(CommonErrorCode.INTERNAL_ERROR, msg);
        }
        OrderDTO dto = envelope.data();
        return new RemoteOrderDTO(dto.id(), dto.orderNo(), dto.amount(), dto.status());
    }
}
