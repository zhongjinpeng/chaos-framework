package com.chaos.examples.crm.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.examples.crm.api.client.CustomerApiClient;
import com.chaos.examples.crm.api.dto.CustomerProfileDTO;
import com.chaos.examples.crm.api.error.CrmErrorCode;
import com.chaos.examples.crm.api.request.CreateCustomerApiRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.FeignClient;

/**
 * CRM 公开 API 契约单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class CustomerApiContractTest {

    @Test
    void shouldDeclareExpectedFeignServiceAndValidateRequest() {
        FeignClient feignClient = CustomerApiClient.class.getAnnotation(FeignClient.class);
        assertThat(feignClient).isNotNull();
        assertThat(feignClient.name()).isEqualTo("example-crm-service");
        assertThat(feignClient.path()).isEqualTo("/api/crm/customers");

        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            Validator validator = factory.getValidator();
            assertThat(validator.validate(new CreateCustomerApiRequest("CUST-001", "张三", "13800138000", "VIP")))
                    .isEmpty();
            assertThat(validator.validate(new CreateCustomerApiRequest("", "张三", "bad-mobile", "VIP")))
                    .hasSize(2);
        }

        assertThat(CrmErrorCode.CUSTOMER_NOT_FOUND.code()).isEqualTo("CRM_CUSTOMER_NOT_FOUND");
        assertThat(CrmErrorCode.CUSTOMER_FROZEN.code()).isEqualTo("CRM_CUSTOMER_STATE_CONFLICT");
    }

    @Test
    void customerProfileShouldRoundTripAsJsonContract() throws Exception {
        ObjectMapper objectMapper = JsonMapper.builder().addModule(new JavaTimeModule()).build();
        CustomerProfileDTO profile = new CustomerProfileDTO(1L, "CUST-001", "张三", "VIP", "ACTIVE",
                LocalDateTime.of(2026, 12, 5, 8, 0));

        String json = objectMapper.writeValueAsString(profile);

        assertThat(json).contains("\"customerCode\":\"CUST-001\"");
        assertThat(objectMapper.readValue(json, CustomerProfileDTO.class)).isEqualTo(profile);
    }
}
