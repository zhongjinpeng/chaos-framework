package com.chaos.examples.crm.customer;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.dict.EnumDictionaryProvider;
import com.chaos.examples.crm.customer.model.enums.CustomerStatus;
import com.chaos.examples.crm.customer.model.vo.CustomerVO;
import com.chaos.web.dict.DictJacksonModule;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 客户视图的 JSON 输出：状态追加字典文案，手机号脱敏。
 *
 * @author Michael
 * @since 1.0.0
 */
class CustomerVOJsonTest {

    @Test
    void statusShouldCarryDictionaryLabel() throws Exception {
        ObjectMapper objectMapper = JsonMapper.builder()
                .addModule(new JavaTimeModule())
                .addModule(new DictJacksonModule(new EnumDictionaryProvider(
                        Map.of(CustomerStatus.DICT_TYPE, CustomerStatus.class))))
                .build();
        CustomerVO frozen = new CustomerVO(1L, "CUST-001", "张三", "13800138000", "VIP",
                CustomerStatus.FROZEN.code(), null);

        JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(frozen));

        assertThat(json.get("status").asText()).isEqualTo("FROZEN");
        assertThat(json.get("statusLabel").asText()).isEqualTo("已冻结");
    }
}
