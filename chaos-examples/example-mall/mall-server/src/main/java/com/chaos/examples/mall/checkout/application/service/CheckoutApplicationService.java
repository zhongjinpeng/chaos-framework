package com.chaos.examples.mall.checkout.application.service;

import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.examples.mall.checkout.application.command.SubmitCheckoutCommand;
import com.chaos.examples.mall.checkout.application.port.OrderRemotePort;
import com.chaos.examples.mall.checkout.application.port.dto.RemoteOrderDTO;
import com.chaos.examples.mall.checkout.application.result.CheckoutResult;
import com.chaos.examples.mall.checkout.domain.model.checkoutreceipt.CheckoutReceipt;
import com.chaos.examples.mall.inventory.facade.InventoryFacade;
import com.chaos.examples.mall.inventory.facade.command.ReserveStockCommand;
import com.chaos.examples.mall.inventory.facade.dto.StockReservationDTO;
import com.chaos.examples.mall.promotion.facade.PromotionFacade;
import com.chaos.examples.mall.promotion.facade.dto.DiscountQuoteDTO;
import com.chaos.process.saga.SagaCoordinator;
import com.chaos.process.saga.SagaExecutionResult;
import com.chaos.process.saga.SagaStep;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.auth.LoginUserProvider;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * 商城结算编排应用服务。
 *
 * <p>直观展示：</p>
 * <ol>
 *     <li><b>同服务跨子模块调用</b>：通过门面 {@link PromotionFacade} 与 {@link InventoryFacade} 协同兄弟子模块；</li>
 *     <li><b>跨微服务远程调用与 Saga 逆向补偿</b>：通过防腐端口 {@link OrderRemotePort} 远程调用 {@code example-order} 服务，
 *     远程失败时自动逆向释放已预占的本地库存。</li>
 * </ol>
 *
 * @author Michael
 * @since 1.0.0
 */
@Service
public class CheckoutApplicationService {

    private final PromotionFacade promotionFacade;

    private final InventoryFacade inventoryFacade;

    private final OrderRemotePort orderRemotePort;

    private final LoginUserProvider loginUserProvider;

    private final SagaCoordinator sagaCoordinator;

    public CheckoutApplicationService(
            PromotionFacade promotionFacade,
            InventoryFacade inventoryFacade,
            OrderRemotePort orderRemotePort,
            LoginUserProvider loginUserProvider) {
        this.promotionFacade = promotionFacade;
        this.inventoryFacade = inventoryFacade;
        this.orderRemotePort = orderRemotePort;
        this.loginUserProvider = loginUserProvider;
        this.sagaCoordinator = new SagaCoordinator();
    }

    /**
     * 提交结算下单请求。
     */
    public CheckoutResult submitCheckout(SubmitCheckoutCommand command) {
        LoginUser user = loginUserProvider.currentUser()
                .orElseThrow(() -> new BizException(CommonErrorCode.UNAUTHORIZED));
        if (user.tenantId() == null || user.tenantId().isBlank()) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "当前用户未绑定租户");
        }

        CheckoutReceipt receipt = CheckoutReceipt.create(
                command.orderNo(), command.skuCode(), command.quantity(), command.unitPrice());

        DiscountQuoteDTO quote = promotionFacade.quoteDiscount(
                user.tenantId(), command.couponCode(), receipt.originalAmount());

        SagaFlowState state = new SagaFlowState();
        List<SagaStep<SagaFlowState>> steps = List.of(
                new SagaStep<>() {
                    @Override
                    public String name() {
                        return "reserve-local-inventory";
                    }

                    @Override
                    public void execute(SagaFlowState flowState) {
                        flowState.reservation = inventoryFacade.reserve(new ReserveStockCommand(
                                receipt.orderNo(), user.tenantId(), receipt.skuCode(), receipt.quantity()));
                    }

                    @Override
                    public void compensate(SagaFlowState flowState) {
                        if (flowState.reservation != null) {
                            inventoryFacade.release(flowState.reservation.reservationId());
                        }
                    }
                },
                new SagaStep<>() {
                    @Override
                    public String name() {
                        return "create-remote-order";
                    }

                    @Override
                    public void execute(SagaFlowState flowState) {
                        flowState.remoteOrder = orderRemotePort.createRemoteOrder(
                                receipt.orderNo(), user.userId(), quote.payableAmount());
                    }

                    @Override
                    public void compensate(SagaFlowState flowState) {
                        // 末尾步骤无需后置补偿
                    }
                }
        );

        SagaExecutionResult sagaResult = sagaCoordinator.execute("mall-checkout-submit", steps, state);
        if (!sagaResult.completed()) {
            throw sagaResult.failure();
        }

        return new CheckoutResult(
                state.remoteOrder.orderId(),
                state.remoteOrder.orderNo(),
                state.reservation.reservationId(),
                receipt.originalAmount(),
                quote.discountAmount(),
                quote.payableAmount(),
                state.remoteOrder.status());
    }

    private static final class SagaFlowState {

        private StockReservationDTO reservation;

        private RemoteOrderDTO remoteOrder;
    }
}
