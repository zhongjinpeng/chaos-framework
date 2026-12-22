package com.chaos.web.config;

import com.chaos.core.constant.ChaosJsonAttributes;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.SerializationContext;
import java.io.IOException;

/**
 * 仅把超出 JavaScript 安全整数范围的 Long 输出为字符串，普通计数仍输出数字。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class SafeLongSerializer extends ValueSerializer<Long> {
    @Override
    public void serialize(Long value, JsonGenerator generator, SerializationContext provider) {
        if ((value > 9007199254740991L || value < -9007199254740991L)
                && !Boolean.TRUE.equals(provider.getAttribute(ChaosJsonAttributes.RAW_VALUES))) {
            generator.writeString(value.toString());
        } else {
            generator.writeNumber(value);
        }
    }
}
