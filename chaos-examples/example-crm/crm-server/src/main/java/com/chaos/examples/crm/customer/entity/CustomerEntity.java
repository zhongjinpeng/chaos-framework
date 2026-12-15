package com.chaos.examples.crm.customer.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.chaos.mybatis.entity.BaseEntity;

/**
 * 客户档案数据库实体（Entity）。
 *
 * <p>严格限制在 {@code crm-customer} 模块内部持久层与服务实现层使用，禁止向 Controller 响应或兄弟子模块直接暴露。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@TableName("crm_customer")
public class CustomerEntity extends BaseEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;

    private String customerCode;

    private String name;

    private String mobile;

    private String level;

    private String status;

    @Version
    private Long version;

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

    public String getCustomerCode() {
        return customerCode;
    }

    public void setCustomerCode(String customerCode) {
        this.customerCode = customerCode;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getMobile() {
        return mobile;
    }

    public void setMobile(String mobile) {
        this.mobile = mobile;
    }

    public String getLevel() {
        return level;
    }

    public void setLevel(String level) {
        this.level = level;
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
