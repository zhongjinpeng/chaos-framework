package com.chaos.web.reactive.jackson;

import com.chaos.core.constant.ChaosJsonAttributes;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.SerializationContext;
import java.io.IOException;

/**
 * 响应式侧 JS 安全大整数序列化器：仅将超出 {@code ±9007199254740991L}（{@code ±(2^53 - 1)}）范围的 {@link Long}
 * 输出为 JSON 字符串，常规计数与时间戳仍保持 JSON 数字类型。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ReactiveSafeLongSerializer extends ValueSerializer<Long> {

    private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;
    private static final long MIN_SAFE_INTEGER = -9_007_199_254_740_991L;

    @Override
    public void serialize(Long value, JsonGenerator generator, SerializationContext provider) {
        if (value == null) {
            generator.writeNull();
            return;
        }
        if ((value > MAX_SAFE_INTEGER || value < MIN_SAFE_INTEGER)
                && !Boolean.TRUE.equals(provider.getAttribute(ChaosJsonAttributes.RAW_VALUES))) {
            generator.writeString(value.toString());
        } else {
            generator.writeNumber(value);
        }
    }
}
