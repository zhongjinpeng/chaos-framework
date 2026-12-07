package com.chaos.examples.crm.ticket.client.http;

import com.chaos.core.result.DefaultApiResult;
import com.chaos.examples.order.api.dto.OrderDTO;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

/**
 * 基于 Spring 6 {@code @HttpExchange}（配合 {@code ServiceRestClients}）的轻量级远程订单查询客户端。
 *
 * <p>在不启用 Spring Cloud OpenFeign 的轻量部署模式下，可通过 {@code ServiceRestClients.createProxy(...)}
 * 生成动态代理，同样自动透传 W3C {@code traceparent}、{@code X-Tenant-Id} 与服务间 {@code Bearer} 令牌。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@HttpExchange("/api/orders")
public interface OrderLookupHttpExchange {

    /**
     * 按订单号查询远程订单统一响应信封。
     *
     * @param orderNo 订单编号
     * @return 统一响应包装的 {@link OrderDTO}
     */
    @GetExchange("/detail")
    DefaultApiResult<OrderDTO> getByOrderNo(@RequestParam("orderNo") String orderNo);
}
