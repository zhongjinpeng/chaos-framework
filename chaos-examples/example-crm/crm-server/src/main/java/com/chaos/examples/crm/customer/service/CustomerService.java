package com.chaos.examples.crm.customer.service;

import com.chaos.examples.crm.customer.model.dto.CreateCustomerDTO;
import com.chaos.examples.crm.customer.model.vo.CustomerVO;

/**
 * 客户档案业务服务接口（LAYERED 架构下同时承担本模块 Service 与同服务兄弟模块调用入口）。
 *
 * <p>同一微服务内的兄弟模块（如 {@code crm-ticket}）仅允许注入本接口及使用 {@code model.dto/vo}，
 * 严禁绕过本接口直接依赖 {@code CustomerServiceImpl}、{@code CustomerMapper} 或 {@code CustomerEntity}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface CustomerService {

    /**
     * 注册新建客户档案，并在事务内发布客户注册事件。
     *
     * @param dto 创建客户 DTO
     * @return 客户视图对象
     */
    CustomerVO createCustomer(CreateCustomerDTO dto);

    /**
     * 按主键查询客户档案。
     *
     * @param customerId 客户主键
     * @return 客户视图对象
     */
    CustomerVO getCustomerById(Long customerId);

    /**
     * 校验并返回处于激活（{@code ACTIVE}）状态的客户档案；不存在或已冻结时抛出业务异常。
     *
     * @param customerId 客户主键
     * @return 处于激活状态的客户视图对象
     */
    CustomerVO getRequiredActiveCustomer(Long customerId);

    /**
     * 冻结指定客户档案。
     *
     * @param customerId 客户主键
     */
    void freezeCustomer(Long customerId);
}
