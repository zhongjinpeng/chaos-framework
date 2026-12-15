package com.chaos.examples.mall.checkout.application.service;

import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.examples.mall.checkout.application.command.SubmitCheckoutCommand;
import com.chaos.examples.mall.checkout.application.result.CheckoutResult;
import com.chaos.examples.mall.checkout.application.saga.CheckoutSagaContext;
import com.chaos.examples.mall.checkout.domain.model.checkoutreceipt.CheckoutReceipt;
import com.chaos.examples.mall.promotion.facade.PromotionFacade;
import com.chaos.examples.mall.promotion.facade.dto.DiscountQuoteDTO;
import com.chaos.process.saga.SagaCoordinator;
import com.chaos.process.saga.SagaDefinition;
import com.chaos.process.saga.SagaExecutionResult;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.auth.LoginUserProvider;
import org.springframework.stereotype.Service;

/**
 * 商城结算编排应用服务。
 *
 * <p>直观展示：</p>
 * <ol>
 *     <li><b>同服务跨子模块调用</b>：通过门面 {@link PromotionFacade} 询价，库存预占经 Saga 步骤调用库存门面；</li>
 *     <li><b>跨微服务远程调用与 Saga 逆向补偿</b>：结算 Saga（{@code CheckoutSaga}）预占库存后远程调用 {@code example-order}
 *     建单，远程失败时逆向释放已预占的库存。Saga 由框架装配的 {@link SagaCoordinator} 执行，
 *     {@code chaos.process.saga.store=jdbc} 时进度持久化，进程崩溃后由恢复任务补偿。</li>
 * </ol>
 *
 * @author Michael
 * @since 1.0.0
 */
@Service
public class CheckoutApplicationService {

    private final PromotionFacade promotionFacade;

    private final LoginUserProvider loginUserProvider;

    private final SagaCoordinator sagaCoordinator;

    private final SagaDefinition<CheckoutSagaContext> checkoutSaga;

    public CheckoutApplicationService(
            PromotionFacade promotionFacade,
            LoginUserProvider loginUserProvider,
            SagaCoordinator sagaCoordinator,
            SagaDefinition<CheckoutSagaContext> checkoutSaga) {
        this.promotionFacade = promotionFacade;
        this.loginUserProvider = loginUserProvider;
        this.sagaCoordinator = sagaCoordinator;
        this.checkoutSaga = checkoutSaga;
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

        CheckoutSagaContext context = new CheckoutSagaContext(user.tenantId(), user.userId(), receipt.orderNo(),
                receipt.skuCode(), receipt.quantity(), quote.payableAmount());
        SagaExecutionResult sagaResult = sagaCoordinator.execute(checkoutSaga, context);
        if (!sagaResult.completed()) {
            if (sagaResult.failure() != null) {
                throw sagaResult.failure();
            }
            // 持久化模式下实例被恢复任务接管（执行超过 stale-after）时没有失败根因
            throw new BizException(CommonErrorCode.CONFLICT, "结算处理超时，已转入补偿，请稍后重试");
        }

        return new CheckoutResult(
                context.getRemoteOrderId(),
                context.getRemoteOrderNo(),
                context.getReservationId(),
                receipt.originalAmount(),
                quote.discountAmount(),
                quote.payableAmount(),
                context.getRemoteOrderStatus());
    }
}
