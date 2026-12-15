package com.chaos.examples.mall.checkout.interfaces.rest;

import com.chaos.examples.mall.checkout.application.command.SubmitCheckoutCommand;
import com.chaos.examples.mall.checkout.application.result.CheckoutResult;
import com.chaos.examples.mall.checkout.application.service.CheckoutApplicationService;
import com.chaos.examples.mall.checkout.interfaces.rest.request.SubmitCheckoutRequest;
import com.chaos.examples.mall.checkout.interfaces.rest.response.CheckoutResponse;
import com.chaos.security.annotation.RequireAccess;
import com.chaos.web.idempotent.Idempotent;
import jakarta.validation.Valid;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商城结算 REST 控制器。
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@RestController
@RequestMapping("/api/mall/checkouts")
public class CheckoutController {

    private final CheckoutApplicationService checkoutApplicationService;

    public CheckoutController(CheckoutApplicationService checkoutApplicationService) {
        this.checkoutApplicationService = checkoutApplicationService;
    }

    /**
     * 提交结算下单请求。
     */
    @PostMapping("/submit")
    @Idempotent
    @RequireAccess(action = "checkout:submit", resourceType = "checkout", resourceId = "#request.orderNo")
    public CheckoutResponse submit(@Valid @RequestBody SubmitCheckoutRequest request) {
        CheckoutResult result = checkoutApplicationService.submitCheckout(new SubmitCheckoutCommand(
                request.orderNo(),
                request.skuCode(),
                request.quantity(),
                request.unitPrice(),
                request.couponCode()));
        return CheckoutResponse.from(result);
    }
}
