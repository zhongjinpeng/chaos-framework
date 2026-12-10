package com.chaos.examples.mall.inventory.facade;

import com.chaos.examples.mall.inventory.facade.command.ReserveStockCommand;
import com.chaos.examples.mall.inventory.facade.dto.StockReservationDTO;

/**
 * 库存子模块对外公开门面接口。
 *
 * <p>同一服务内的其他子模块（如 {@code mall-checkout}）只能通过本接口调用库存能力，
 * 禁止跨子模块引用 {@code inventory.domain} 或 {@code inventory.application} 内部类。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface InventoryFacade {

    /**
     * 预占指定 SKU 库存。
     *
     * @param command 预占命令
     * @return 预占结果 DTO
     */
    StockReservationDTO reserve(ReserveStockCommand command);

    /**
     * 幂等释放已预占的库存（供远程建单失败时 Saga 逆向补偿调用）。
     *
     * <p>实际释放时发布 {@code StockReleasedEvent}；重复释放同一流水号不会重复发布。</p>
     *
     * @param reservationId 预占流水号
     */
    void release(String reservationId);

    /**
     * 查询指定租户下 SKU 的可用库存数（库存按租户隔离）。
     *
     * @param tenantId 租户
     * @param skuCode SKU 编码
     * @return 可用库存
     */
    int availableQuantity(String tenantId, String skuCode);
}
