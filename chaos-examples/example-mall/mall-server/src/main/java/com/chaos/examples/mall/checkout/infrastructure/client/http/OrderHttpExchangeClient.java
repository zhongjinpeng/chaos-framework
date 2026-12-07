package com.chaos.examples.mall.checkout.infrastructure.client.http;

import com.chaos.core.result.DefaultApiResult;
import com.chaos.examples.order.api.dto.OrderDTO;
import com.chaos.examples.order.api.request.CreateOrderApiRequest;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/**
 * 基于 Spring 6 {@code @HttpExchange} 的轻量远程客户端契约（不引入 OpenFeign 时的替代方案）。
 *
 * @author Michael
 * @since 1.0.0
 */
@HttpExchange("/api/orders")
public interface OrderHttpExchangeClient {

    /**
     * 调用远程订单创建接口。
     *
     * @param request 创建订单参数
     * @return 标准统一响应信封
     */
    @PostExchange("/create")
    DefaultApiResult<OrderDTO> createOrder(@RequestBody CreateOrderApiRequest request);
}
