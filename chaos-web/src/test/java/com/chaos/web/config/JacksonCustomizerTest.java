package com.chaos.web.config;

import tools.jackson.databind.JacksonModule;
import tools.jackson.databind.ser.std.ToStringSerializer;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.assertThat;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.module.SimpleModule;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Jackson 定制器测试。
 */
class JacksonCustomizerTest {

    /**
     * 定制器只能追加模块，不能覆盖此前注册的模块（例如 Boot 注册的 Module Bean）。
     */
    @Test
    void shouldKeepPreviouslyRegisteredModules() throws Exception {
        JsonMapper.Builder builder = JsonMapper.builder();
        SimpleModule customModule = new SimpleModule("custom-module");
        customModule.addSerializer(Marker.class, ToStringSerializer.instance);
        builder.addModule(customModule);

        new JacksonCustomizer().customize(builder);
        ObjectMapper mapper = builder.build();

        assertThat(mapper.registeredModules()).extracting(JacksonModule::getModuleName).contains("custom-module");
        String json = mapper.writeValueAsString(Map.of(
                "date", LocalDate.of(2026, 1, 2),
                "marker", new Marker()));
        assertThat(json).contains("\"2026-01-02\"").contains("\"marker!\"");
    }

    static class Marker {
        @Override
        public String toString() {
            return "marker!";
        }
    }
}
