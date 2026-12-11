package com.chaos.examples.mall.inventory.interfaces.facade;

import com.chaos.examples.mall.inventory.application.result.StockReservationResult;
import com.chaos.examples.mall.inventory.application.service.InventoryApplicationService;
import com.chaos.examples.mall.inventory.facade.InventoryFacade;
import com.chaos.examples.mall.inventory.facade.command.ReserveStockCommand;
import com.chaos.examples.mall.inventory.facade.dto.StockReservationDTO;
import org.springframework.stereotype.Component;

/**
 * 库存门面实现：兄弟业务包进程内调用的入站适配器。
 *
 * <p>与 Controller 同属接口层，只做门面类型与应用层参数、结果之间的转换，业务规则在
 * {@link InventoryApplicationService}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Component
public class InventoryFacadeImpl implements InventoryFacade {

    private final InventoryApplicationService inventoryApplicationService;

    public InventoryFacadeImpl(InventoryApplicationService inventoryApplicationService) {
        this.inventoryApplicationService = inventoryApplicationService;
    }

    @Override
    public StockReservationDTO reserve(ReserveStockCommand command) {
        StockReservationResult result = inventoryApplicationService.reserve(
                command.tenantId(), command.skuCode(), command.quantity());
        return new StockReservationDTO(
                result.reservationId(), result.skuCode(), result.reservedQuantity(), result.remainingQuantity());
    }

    @Override
    public void release(String reservationId) {
        inventoryApplicationService.release(reservationId);
    }

    @Override
    public int availableQuantity(String tenantId, String skuCode) {
        return inventoryApplicationService.availableQuantity(tenantId, skuCode);
    }
}
