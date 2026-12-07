package com.chaos.examples.mall.inventory.facade.dto;

/**
 * 库存预占门面返回传输对象（DTO）。
 *
 * @param reservationId 预占流水号（用于失败时逆向释放）
 * @param skuCode 商品 SKU 编码
 * @param reservedQuantity 本次预占数量
 * @param remainingQuantity 扣减后剩余可用库存
 * @author Michael
 * @since 1.0.0
 */
public record StockReservationDTO(
        String reservationId,
        String skuCode,
        int reservedQuantity,
        int remainingQuantity
) {
}
