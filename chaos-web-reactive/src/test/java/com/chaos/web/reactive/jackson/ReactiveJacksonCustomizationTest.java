package com.chaos.web.reactive.jackson;

import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.sensitive.Sensitive;
import com.chaos.core.sensitive.SensitiveStrategy;
import com.fasterxml.jackson.annotation.JsonProperty;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.ser.std.ToStringSerializer;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

/**
 * WebFlux 响应式栈 Jackson 序列化定制（{@code @Sensitive} 脱敏、{@code SafeLong}、{@code JavaTime}）单元测试。
 */
class ReactiveJacksonCustomizationTest {

    @Test
    void shouldMaskSensitiveFieldsSerializeUnsafeLongAsStringAndFormatJavaTime() throws Exception {
        JsonMapper.Builder builder = JsonMapper.builder();
        SimpleModule existing = new SimpleModule("existing-module");
        existing.addSerializer(CustomTag.class, ToStringSerializer.instance);
        builder.addModule(existing);

        new ReactiveJacksonCustomizer(true).customize(builder);
        ObjectMapper mapper = builder.build();

        ReactiveCustomerView recordView = new ReactiveCustomerView(
                9_007_199_254_740_993L,
                42L,
                "欧阳锋阳",
                "13800138000",
                "michael@chaos.io",
                "top-secret-token",
                LocalDate.of(2026, 5, 1),
                LocalDateTime.of(2026, 5, 1, 14, 30, 0),
                new CustomTag("vip"));

        String raw = mapper.writeValueAsString(recordView);
        JsonNode root = mapper.readTree(raw);

        assertThat(root.get("id").isString()).isTrue();
        assertThat(root.get("id").stringValue()).isEqualTo("9007199254740993");
        assertThat(root.get("orderCount").isNumber()).isTrue();
        assertThat(root.get("orderCount").longValue()).isEqualTo(42L);
        assertThat(root.get("name").stringValue()).isEqualTo("欧**阳");
        assertThat(root.get("mobile").stringValue()).isEqualTo("138****8000");
        assertThat(root.get("user_email").stringValue()).isEqualTo("m***@chaos.io");
        assertThat(root.get("apiKey").stringValue()).isEqualTo("******");
        assertThat(root.get("birthDate").stringValue()).isEqualTo("2026-05-01");
        assertThat(root.get("createdAt").stringValue()).isEqualTo("2026-05-01T14:30:00");
        assertThat(root.get("tag").stringValue()).isEqualTo("tag:vip");
        assertThat(raw).doesNotContain("13800138000").doesNotContain("top-secret-token");

        PojoSensitiveView pojo = new PojoSensitiveView("11010119900307123X");
        assertThat(mapper.writeValueAsString(pojo)).contains("\"110***********123X\"");
    }

    @Test
    void shouldKeepLargeLongAsNumberWhenLongToStringDisabled() throws Exception {
        JsonMapper.Builder builder = JsonMapper.builder();
        new ReactiveJacksonCustomizer(false).customize(builder);
        ObjectMapper mapper = builder.build();

        JsonNode root = mapper.readTree(mapper.writeValueAsString(new IdHolder(9_007_199_254_740_993L)));
        assertThat(root.get("id").isNumber()).isTrue();
    }

    record IdHolder(Long id) {
    }

    record ReactiveCustomerView(
            Long id,
            long orderCount,
            @Sensitive(SensitiveStrategy.NAME) String name,
            @Sensitive(SensitiveStrategy.MOBILE) String mobile,
            @JsonProperty("user_email") @Sensitive(SensitiveStrategy.EMAIL) String email,
            @Sensitive(SensitiveStrategy.SECRET) String apiKey,
            LocalDate birthDate,
            LocalDateTime createdAt,
            CustomTag tag) {

        @Override
        public String mobile() {
            return mobile == null ? null : mobile.trim();
        }
    }

    static final class PojoSensitiveView {

        @Sensitive(SensitiveStrategy.ID_CARD)
        private final String idCard;

        PojoSensitiveView(String idCard) {
            this.idCard = idCard;
        }

        public String getIdCard() {
            return idCard;
        }
    }

    record CustomTag(String code) {
        @Override
        public String toString() {
            return "tag:" + code;
        }
    }
}
