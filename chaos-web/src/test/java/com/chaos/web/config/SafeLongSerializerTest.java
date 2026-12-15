package com.chaos.web.config;

import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.assertThat;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.module.SimpleModule;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SafeLongSerializerTest {
    @Test
    void roundTripsUnsafeIdsWithoutChangingSafeCountsOrDecimals() throws Exception {
        var module = new SimpleModule().addSerializer(Long.class, new SafeLongSerializer())
                .addSerializer(Long.TYPE, new SafeLongSerializer());
        var mapper = JsonMapper.builder().addModule(module).build();
        var json = mapper.readTree(mapper.writeValueAsString(Map.of(
                "id", 9007199254740993L, "count", 12L, "amount", new BigDecimal("12.50"),
                "min", Long.MIN_VALUE, "max", Long.MAX_VALUE, "boundary", 9007199254740991L)));
        assertThat(json.get("id").stringValue()).isEqualTo("9007199254740993");
        assertThat(json.get("min").stringValue()).isEqualTo(Long.toString(Long.MIN_VALUE));
        assertThat(json.get("max").stringValue()).isEqualTo(Long.toString(Long.MAX_VALUE));
        assertThat(json.get("count").isNumber()).isTrue();
        assertThat(json.get("amount").isNumber()).isTrue();
        assertThat(json.get("boundary").isNumber()).isTrue();
        assertThat(mapper.readValue(json.get("id").toString(), Long.class)).isEqualTo(9007199254740993L);
    }
}
