package com.chaos.examples.crm.customer.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.chaos.examples.crm.customer.entity.CustomerEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 客户档案 MyBatis-Plus Mapper 接口。
 *
 * <p>仅允许 {@code crm-customer} 自身的 {@code CustomerServiceImpl} 调用，禁止兄弟子模块跨模块直连该 Mapper。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Mapper
public interface CustomerMapper extends BaseMapper<CustomerEntity> {
}
