package com.chaos.examples.mall.checkout.infrastructure.client.adapter;

import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.examples.mall.checkout.application.port.OrderRemotePort;
import com.chaos.examples.mall.checkout.application.port.dto.RemoteOrderDTO;
import com.chaos.examples.order.api.client.OrderHttpApi;
import com.chaos.examples.order.api.dto.OrderDTO;
import com.chaos.examples.order.api.request.CreateOrderApiRequest;
import java.math.BigDecimal;
import java.util.Objects;

/**
 * 基于订单服务公开 {@code @HttpExchange} 契约 {@link OrderHttpApi}（{@code ServiceRestClients} 代理）的远程订单防腐层适配器。
 *
 * <p>由 {@code example.order-client.type=http-exchange} 启用，装配见
 * {@code checkout.infrastructure.config.CheckoutRemoteClientConfiguration}。统一响应信封由 {@code ServiceRestClients}
 * 拆包，下游错误码已翻译为业务异常；本类只负责把订单契约 DTO 转换为结算应用层自有的 {@link RemoteOrderDTO}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RestClientOrderRemoteAdapter implements OrderRemotePort {

    private final OrderHttpApi orderHttpApi;

    public RestClientOrderRemoteAdapter(OrderHttpApi orderHttpApi) {
        this.orderHttpApi = Objects.requireNonNull(orderHttpApi, "orderHttpApi must not be null");
    }

    @Override
    public RemoteOrderDTO createRemoteOrder(String orderNo, String buyerId, BigDecimal payableAmount) {
        OrderDTO dto = orderHttpApi.createOrder(new CreateOrderApiRequest(orderNo, buyerId, payableAmount));
        if (dto == null) {
            throw new BizException(CommonErrorCode.INTERNAL_ERROR, "远程订单服务未返回订单数据");
        }
        return new RemoteOrderDTO(dto.id(), dto.orderNo(), dto.amount(), dto.status());
    }
}
