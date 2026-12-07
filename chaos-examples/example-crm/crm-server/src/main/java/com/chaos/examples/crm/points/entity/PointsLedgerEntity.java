package com.chaos.examples.crm.points.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.chaos.mybatis.entity.BaseEntity;

/**
 * 客户积分台账数据库实体（Entity）。
 *
 * <p>严格限制在 {@code crm-points} 内部持久层与服务实现层使用，禁止向 Controller 或兄弟子模块直接暴露。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@TableName("crm_points_ledger")
public class PointsLedgerEntity extends BaseEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;

    private Long customerId;

    private Integer deltaPoints;

    private String reason;

    private String refBizNo;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getTenantId() {
        return tenantId;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    public Long getCustomerId() {
        return customerId;
    }

    public void setCustomerId(Long customerId) {
        this.customerId = customerId;
    }

    public Integer getDeltaPoints() {
        return deltaPoints;
    }

    public void setDeltaPoints(Integer deltaPoints) {
        this.deltaPoints = deltaPoints;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public String getRefBizNo() {
        return refBizNo;
    }

    public void setRefBizNo(String refBizNo) {
        this.refBizNo = refBizNo;
    }
}
