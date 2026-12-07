package com.chaos.examples.crm.ticket.client.impl;

import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.result.DefaultApiResult;
import com.chaos.examples.crm.ticket.client.OrderRemoteClient;
import com.chaos.examples.crm.ticket.client.http.OrderLookupHttpExchange;
import com.chaos.examples.order.api.dto.OrderDTO;
import java.util.Objects;

/**
 * 基于 {@link OrderLookupHttpExchange}（{@code ServiceRestClients}）的远程订单核验实现。
 *
 * @author Michael
 * @since 1.0.0
 */
public class RestOrderRemoteClientImpl implements OrderRemoteClient {

    private final OrderLookupHttpExchange orderLookupHttpExchange;

    public RestOrderRemoteClientImpl(OrderLookupHttpExchange orderLookupHttpExchange) {
        this.orderLookupHttpExchange = Objects.requireNonNull(orderLookupHttpExchange, "lookupHttpExchange must not be null");
    }

    @Override
    public OrderDTO getVerifiedOrder(String orderNo) {
        DefaultApiResult<OrderDTO> envelope = orderLookupHttpExchange.getByOrderNo(orderNo);
        if (envelope == null || !envelope.isSuccess() || envelope.data() == null) {
            String message = envelope == null ? "远程订单服务未返回有效响应" : envelope.message();
            throw new BizException(CommonErrorCode.INTERNAL_ERROR, message);
        }
        return envelope.data();
    }
}
