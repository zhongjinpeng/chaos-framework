package com.chaos.examples.crm.customer;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.dict.EnumDictionaryProvider;
import com.chaos.examples.crm.customer.model.enums.CustomerStatus;
import com.chaos.examples.crm.customer.model.vo.CustomerVO;
import com.chaos.web.dict.DictJacksonModule;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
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
                .addModule(new DictJacksonModule(new EnumDictionaryProvider(
                        Map.of(CustomerStatus.DICT_TYPE, CustomerStatus.class))))
                .build();
        CustomerVO frozen = new CustomerVO(1L, "CUST-001", "张三", "13800138000", "VIP",
                CustomerStatus.FROZEN.code(), null);

        JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(frozen));

        assertThat(json.get("status").asString()).isEqualTo("FROZEN");
        assertThat(json.get("statusLabel").asString()).isEqualTo("已冻结");
    }
}
