package com.chaos.examples.crm.api.client;

import com.chaos.examples.crm.api.dto.CustomerProfileDTO;
import com.chaos.examples.crm.api.request.CreateCustomerApiRequest;
import jakarta.validation.Valid;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * CRM 客户服务对外 OpenFeign 客户端契约。
 *
 * <p>外部微服务只需依赖 {@code example-crm-api} 即可声明式调用客户档案能力，不会传递引入任何持久层依赖。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@FeignClient(name = "example-crm-service", path = "/api/crm/customers")
public interface CustomerApiClient {

    /**
     * 按客户主键查询客户档案。
     *
     * @param customerId 客户主键
     * @return 客户档案 DTO
     */
    @GetMapping("/detail")
    CustomerProfileDTO getCustomer(@RequestParam("customerId") Long customerId);

    /**
     * 创建客户档案。
     *
     * @param request 创建客户请求
     * @return 新建客户档案 DTO
     */
    @PostMapping("/create")
    CustomerProfileDTO createCustomer(@Valid @RequestBody CreateCustomerApiRequest request);
}
