package com.chaos.examples.mall.checkout.application.port;

import com.chaos.examples.mall.checkout.application.port.dto.RemoteOrderDTO;
import java.math.BigDecimal;

/**
 * 远程订单微服务出站调用防腐端口（Anti-Corruption Layer Outbound Port）。
 *
 * @author Michael
 * @since 1.0.0
 */
public interface OrderRemotePort {

    /**
     * 调用外部订单服务创建正式交易订单。
     *
     * @param orderNo 订单号
     * @param buyerId 买家用户 ID
     * @param payableAmount 折后应付金额
     * @return 远程订单创建结果 DTO
     */
    RemoteOrderDTO createRemoteOrder(String orderNo, String buyerId, BigDecimal payableAmount);
}
