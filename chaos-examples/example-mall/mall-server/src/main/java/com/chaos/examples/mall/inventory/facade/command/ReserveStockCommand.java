package com.chaos.examples.mall.inventory.facade.command;

import java.util.Objects;

/**
 * 库存预占门面入参命令（同服务跨子模块公开契约）。
 *
 * @param orderNo 关联订单号
 * @param tenantId 租户标识
 * @param skuCode 商品 SKU 编码
 * @param quantity 预占数量（必须大于 0）
 * @author Michael
 * @since 1.0.0
 */
public record ReserveStockCommand(
        String orderNo,
        String tenantId,
        String skuCode,
        int quantity
) {

    public ReserveStockCommand {
        Objects.requireNonNull(orderNo, "orderNo must not be null");
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(skuCode, "skuCode must not be null");
        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be greater than 0");
        }
    }
}
