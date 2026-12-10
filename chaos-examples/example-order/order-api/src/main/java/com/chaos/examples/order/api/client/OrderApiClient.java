package com.chaos.examples.order.api.client;

import com.chaos.core.result.PageResult;
import com.chaos.examples.order.api.dto.OrderDTO;
import com.chaos.examples.order.api.request.CreateOrderApiRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * 订单服务对外 OpenFeign 客户端契约。
 *
 * <p>消费方服务引入 {@code chaos-cloud-starter} 与 {@code example-order-api} 后，
 * 配合 {@code ChaosFeignResultDecoder} 可自动解包服务端 {@code Result<T>} 统一响应。</p>
 *
 * <p>不使用 OpenFeign 的消费方使用同一契约的 {@code @HttpExchange} 版本 {@link OrderHttpApi}；
 * 新增或修改接口时两份声明必须同步，订单服务的契约测试会逐方法比对并校验服务端控制器。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@FeignClient(name = "example-order-service", path = "/api/orders")
public interface OrderApiClient {

    /**
     * 分页查询当前租户订单。
     */
    @GetMapping("/page")
    PageResult<OrderDTO> pageOrders(
            @RequestParam(name = "current", defaultValue = "1") @Positive long current,
            @RequestParam(name = "size", defaultValue = "10") @Positive @Max(100) long size);

    /**
     * 创建订单。
     */
    @PostMapping("/create")
    OrderDTO createOrder(@Valid @RequestBody CreateOrderApiRequest request);

    /**
     * 按订单号查询订单详情（供售后工单等下游服务核验原订单）。
     *
     * <p>契约方法必须是抽象方法：Feign 对接口 {@code default} 方法直接执行方法体、不发起 HTTP 调用。</p>
     *
     * @param orderNo 订单编号
     * @return 订单详情；订单不存在时服务端返回 {@code NOT_FOUND} 错误，由 Feign 错误解码器转换为异常
     */
    @GetMapping("/detail")
    OrderDTO getByOrderNo(@RequestParam("orderNo") String orderNo);
}
