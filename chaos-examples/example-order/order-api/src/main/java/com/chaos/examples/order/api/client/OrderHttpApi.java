package com.chaos.examples.order.api.client;

import com.chaos.core.result.PageResult;
import com.chaos.examples.order.api.dto.OrderDTO;
import com.chaos.examples.order.api.request.CreateOrderApiRequest;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/**
 * 订单服务对外 Spring 6 {@code @HttpExchange} 声明式 HTTP 契约。
 *
 * <p>与 OpenFeign 契约 {@link OrderApiClient} 描述同一组接口（OpenFeign 不能直接消费 {@code @HttpExchange}，
 * 因此两份声明并存），两者的 HTTP 方法、路径与参数由订单服务的契约测试逐一比对，并校验服务端控制器确实提供这些接口。
 * 消费方禁止再自行声明订单服务的 HTTP 接口，统一通过 {@code ServiceRestClients#createProxy} 为本接口生成代理，
 * 自动透传 W3C Trace、租户与服务间令牌，并拆包服务端 {@code Result<T>} 统一响应信封。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@HttpExchange("/api/orders")
public interface OrderHttpApi {

    /**
     * 分页查询当前租户订单。
     *
     * @param current 页码，从 1 开始
     * @param size 每页条数，最大 100
     * @return 订单分页结果
     */
    @GetExchange("/page")
    PageResult<OrderDTO> pageOrders(
            @RequestParam(name = "current", defaultValue = "1") long current,
            @RequestParam(name = "size", defaultValue = "10") long size);

    /**
     * 创建订单。
     *
     * @param request 创建订单参数
     * @return 创建后的订单
     */
    @PostExchange("/create")
    OrderDTO createOrder(@RequestBody CreateOrderApiRequest request);

    /**
     * 按订单号查询订单详情。
     *
     * @param orderNo 订单编号
     * @return 订单详情；订单不存在时服务端返回 {@code ORDER_NOT_FOUND}，由错误码翻译器转换为业务异常
     */
    @GetExchange("/detail")
    OrderDTO getByOrderNo(@RequestParam("orderNo") String orderNo);
}
