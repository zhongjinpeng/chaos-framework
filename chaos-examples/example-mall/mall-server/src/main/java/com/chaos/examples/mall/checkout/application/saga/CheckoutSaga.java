package com.chaos.examples.mall.checkout.application.saga;

import com.chaos.examples.mall.checkout.application.port.OrderRemotePort;
import com.chaos.examples.mall.checkout.application.port.dto.RemoteOrderDTO;
import com.chaos.examples.mall.inventory.facade.InventoryFacade;
import com.chaos.examples.mall.inventory.facade.command.ReserveStockCommand;
import com.chaos.process.saga.SagaDefinition;
import com.chaos.process.saga.SagaStep;
import java.util.List;
import java.util.function.Function;

/**
 * 结算 Saga 定义：预占本地库存 → 远程创建订单；远程建单失败（含超时等结果不确定的情况）时释放库存。
 *
 * <p>定义注册为 Spring Bean（见 {@code CheckoutSagaConfiguration}），由框架自动装配的 {@code SagaCoordinator} 执行。
 * {@code chaos.process.saga.store=jdbc} 时每一步之后保存进度，进程崩溃后恢复任务按发起时的租户与用户补偿；
 * 否则只在内存中执行并立即补偿。步骤无状态，输入输出都在 {@link CheckoutSagaContext} 中。</p>
 *
 * @author Michael
 * @since 3.0.0
 */
public final class CheckoutSaga {

    /**
     * Saga 名称，保存在持久化实例中；改名会导致旧实例无法恢复。
     */
    public static final String NAME = "mall-checkout-submit";

    private CheckoutSaga() {
    }

    /**
     * 构建结算 Saga 定义。
     *
     * @param inventoryFacade 库存门面
     * @param orderRemotePort 远程订单端口
     * @param encoder 上下文编码（通常为 JSON 序列化）
     * @param decoder 上下文解码
     * @return Saga 定义
     */
    public static SagaDefinition<CheckoutSagaContext> definition(
            InventoryFacade inventoryFacade,
            OrderRemotePort orderRemotePort,
            Function<CheckoutSagaContext, String> encoder,
            Function<String, CheckoutSagaContext> decoder) {
        SagaStep<CheckoutSagaContext> reserveInventory = new SagaStep<>() {
            @Override
            public String name() {
                return "reserve-local-inventory";
            }

            @Override
            public void execute(CheckoutSagaContext context) {
                context.setReservationId(inventoryFacade.reserve(new ReserveStockCommand(
                        context.getOrderNo(), context.getTenantId(), context.getSkuCode(), context.getQuantity()))
                        .reservationId());
            }

            @Override
            public void compensate(CheckoutSagaContext context) {
                if (context.getReservationId() != null) {
                    inventoryFacade.release(context.getReservationId());
                }
            }
        };
        SagaStep<CheckoutSagaContext> createRemoteOrder = new SagaStep<>() {
            @Override
            public String name() {
                return "create-remote-order";
            }

            @Override
            public void execute(CheckoutSagaContext context) {
                RemoteOrderDTO remoteOrder = orderRemotePort.createRemoteOrder(
                        context.getOrderNo(), context.getBuyerId(), context.getPayableAmount());
                context.setRemoteOrderId(remoteOrder.orderId());
                context.setRemoteOrderNo(remoteOrder.orderNo());
                context.setRemoteOrderStatus(remoteOrder.status());
            }

            @Override
            public void compensate(CheckoutSagaContext context) {
                // 末尾步骤无需后置补偿
            }
        };
        return new SagaDefinition<>(NAME, List.of(reserveInventory, createRemoteOrder), encoder, decoder);
    }
}
