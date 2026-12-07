package com.chaos.web.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.sensitive.Sensitive;
import com.chaos.core.sensitive.SensitiveStrategy;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

/**
 * {@link SensitiveJacksonSerializer} 对 Java Record 与 POJO 的 JSON 序列化自动脱敏单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class SensitiveJacksonSerializerTest {

    @Test
    void shouldMaskRecordAndPojoFieldsAnnotatedWithSensitive() throws Exception {
        Jackson2ObjectMapperBuilder builder = new Jackson2ObjectMapperBuilder();
        new JacksonCustomizer().customize(builder);
        ObjectMapper mapper = builder.build();

        UserProfileView view = new UserProfileView(
                "欧阳锋阳",
                "13800138000",
                "michael@chaos.io",
                "11010119900307123X",
                "super-secret-api-key");

        String json = mapper.writeValueAsString(view);
        assertThat(json).contains("\"欧**阳\"");
        assertThat(json).contains("\"138****8000\"");
        assertThat(json).contains("\"m***@chaos.io\"");
        assertThat(json).contains("\"110***********123X\"");
        assertThat(json).contains("\"******\"");
        assertThat(json).doesNotContain("13800138000");
        assertThat(json).doesNotContain("super-secret-api-key");
    }

    public record UserProfileView(
            @Sensitive(SensitiveStrategy.NAME) String fullName,
            @Sensitive(SensitiveStrategy.MOBILE) String mobile,
            @Sensitive(SensitiveStrategy.EMAIL) String email,
            @Sensitive(SensitiveStrategy.ID_CARD) String idCard,
            @Sensitive(SensitiveStrategy.SECRET) String apiKey
    ) {
    }
}
