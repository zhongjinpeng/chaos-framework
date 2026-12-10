package com.chaos.examples.order.infrastructure.persistence.po;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.chaos.mybatis.entity.BaseEntity;
import java.math.BigDecimal;

/**
 * 订单持久化对象。
 *
 * @author Michael
 * @since 1.0.0
 */
@TableName("biz_order")
public class OrderPO extends BaseEntity {

    /**
     * 订单主键。
     */
    @TableId
    private Long id;

    /**
     * 订单编号。
     */
    private String orderNo;

    /**
     * 租户 ID。
     */
    private String tenantId;

    /**
     * 买家 ID。
     */
    private String buyerId;

    /**
     * 订单金额。
     */
    private BigDecimal amount;

    /**
     * 订单状态编码（VARCHAR，取值为领域 {@code OrderStatus#code()}，如 CREATED/PAID/CANCELED）。
     *
     * <p>PO 只保存稳定的字符串编码，不引用领域枚举；编码与枚举之间的映射由 {@code OrderConverter} 负责。</p>
     */
    @TableField("status")
    private String status;

    /**
     * 乐观锁版本号。
     */
    @Version
    private Long version;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getOrderNo() {
        return orderNo;
    }

    public void setOrderNo(String orderNo) {
        this.orderNo = orderNo;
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

    public BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Long getVersion() {
        return version;
    }

    public void setVersion(Long version) {
        this.version = version;
    }
}
