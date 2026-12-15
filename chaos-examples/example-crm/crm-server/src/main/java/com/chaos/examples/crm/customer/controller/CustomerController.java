package com.chaos.examples.crm.customer.controller;

import com.chaos.examples.crm.customer.model.dto.CreateCustomerDTO;
import com.chaos.examples.crm.customer.model.vo.CustomerVO;
import com.chaos.examples.crm.customer.service.CustomerService;
import com.chaos.security.annotation.RequireAccess;
import com.chaos.web.idempotent.Idempotent;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 客户档案 REST 控制器（LAYERED 架构 Controller 层）。
 *
 * <p>仅依赖 {@link CustomerService} 与 {@code model.dto/vo}，严禁直接引用 {@code Entity} 或 {@code Mapper}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@RestController
@RequestMapping("/api/crm/customers")
public class CustomerController {

    private final CustomerService customerService;

    public CustomerController(CustomerService customerService) {
        this.customerService = customerService;
    }

    /**
     * 注册新建客户档案。
     */
    @PostMapping("/create")
    @Idempotent
    @RequireAccess(action = "crm:customer:create", resourceType = "customer", resourceId = "#dto.customerCode")
    public CustomerVO create(@Valid @RequestBody CreateCustomerDTO dto) {
        return customerService.createCustomer(dto);
    }

    /**
     * 按主键查询客户档案。
     */
    @GetMapping("/detail")
    @RequireAccess(action = "crm:customer:read", resourceType = "customer", resourceId = "#customerId")
    public CustomerVO getById(@RequestParam @Positive Long customerId) {
        return customerService.getCustomerById(customerId);
    }
}
