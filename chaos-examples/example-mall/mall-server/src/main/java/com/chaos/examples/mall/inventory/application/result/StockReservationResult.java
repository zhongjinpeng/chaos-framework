package com.chaos.examples.mall.inventory.application.result;

/**
 * 库存预占结果。
 *
 * @param reservationId 预占 ID，释放时使用
 * @param skuCode SKU 编码
 * @param reservedQuantity 预占数量
 * @param remainingQuantity 预占后剩余可用库存
 * @author Michael
 * @since 1.0.0
 */
public record StockReservationResult(
        String reservationId,
        String skuCode,
        int reservedQuantity,
        int remainingQuantity
) {
}
