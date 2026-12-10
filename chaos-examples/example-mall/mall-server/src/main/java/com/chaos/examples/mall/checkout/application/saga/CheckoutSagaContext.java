package com.chaos.examples.mall.checkout.application.saga;

import java.math.BigDecimal;

/**
 * 结算 Saga 的跨步骤上下文。
 *
 * <p>每一步成功后由协调器编码保存（{@code chaos.process.saga.store=jdbc} 时写入 {@code chaos_saga_instance}），
 * 进程崩溃后恢复任务据此补偿，因此步骤需要的输入与产生的结果都放在这里，步骤本身不保存状态。
 * 需要可被 JSON 序列化：保留无参构造与 getter/setter。</p>
 *
 * @author Michael
 * @since 3.0.0
 */
public class CheckoutSagaContext {

    private String tenantId;

    private String buyerId;

    private String orderNo;

    private String skuCode;

    private int quantity;

    private BigDecimal payableAmount;

    private String reservationId;

    private Long remoteOrderId;

    private String remoteOrderNo;

    private String remoteOrderStatus;

    public CheckoutSagaContext() {
    }

    /**
     * 创建结算上下文。
     *
     * @param tenantId 租户
     * @param buyerId 买家
     * @param orderNo 订单号
     * @param skuCode SKU
     * @param quantity 数量
     * @param payableAmount 应付金额
     */
    public CheckoutSagaContext(String tenantId, String buyerId, String orderNo, String skuCode, int quantity,
            BigDecimal payableAmount) {
        this.tenantId = tenantId;
        this.buyerId = buyerId;
        this.orderNo = orderNo;
        this.skuCode = skuCode;
        this.quantity = quantity;
        this.payableAmount = payableAmount;
    }

    public String getTenantId() {
        return tenantId;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    public String getBuyerId() {
        return buyerId;
    }

    public void setBuyerId(String buyerId) {
        this.buyerId = buyerId;
    }

    public String getOrderNo() {
        return orderNo;
    }

    public void setOrderNo(String orderNo) {
        this.orderNo = orderNo;
    }

    public String getSkuCode() {
        return skuCode;
    }

    public void setSkuCode(String skuCode) {
        this.skuCode = skuCode;
    }

    public int getQuantity() {
        return quantity;
    }

    public void setQuantity(int quantity) {
        this.quantity = quantity;
    }

    public BigDecimal getPayableAmount() {
        return payableAmount;
    }

    public void setPayableAmount(BigDecimal payableAmount) {
        this.payableAmount = payableAmount;
    }

    public String getReservationId() {
        return reservationId;
    }

    public void setReservationId(String reservationId) {
        this.reservationId = reservationId;
    }

    public Long getRemoteOrderId() {
        return remoteOrderId;
    }

    public void setRemoteOrderId(Long remoteOrderId) {
        this.remoteOrderId = remoteOrderId;
    }

    public String getRemoteOrderNo() {
        return remoteOrderNo;
    }

    public void setRemoteOrderNo(String remoteOrderNo) {
        this.remoteOrderNo = remoteOrderNo;
    }

    public String getRemoteOrderStatus() {
        return remoteOrderStatus;
    }

    public void setRemoteOrderStatus(String remoteOrderStatus) {
        this.remoteOrderStatus = remoteOrderStatus;
    }
}
