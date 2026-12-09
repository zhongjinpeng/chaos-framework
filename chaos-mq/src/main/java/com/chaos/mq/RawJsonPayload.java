package com.chaos.mq;

import com.fasterxml.jackson.annotation.JsonRawValue;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Objects;

/**
 * 原样透传的 JSON 文本载荷。
 *
 * <p>Outbox 出库时若载荷类在当前实例不可加载（滚动发布期间新旧版本混跑、载荷类已下线），无法还原强类型对象，
 * 此时以该类型包装原始 JSON。基于 Jackson 的序列化器（Spring Kafka {@code JsonSerializer}、RocketMQ
 * {@code MappingJackson2MessageConverter} 等）会把它作为原始 JSON 写出，而不是再编码成一个 JSON 字符串；
 * {@code RocketMqMessagePublisher} 直接按字符串发送其 JSON 文本。</p>
 *
 * <p>Jackson 注解只在 Jackson 存在时生效，类本身不依赖 Jackson。</p>
 *
 * @param json 原始 JSON 文本
 * @author Michael
 * @since 1.0.0
 */
public record RawJsonPayload(String json) {

    /**
     * 校验 JSON 文本非空。
     */
    public RawJsonPayload {
        Objects.requireNonNull(json, "json must not be null");
    }

    /**
     * 返回原始 JSON 文本；序列化时原样写出。
     *
     * @return 原始 JSON 文本
     */
    @Override
    @JsonValue
    @JsonRawValue
    public String json() {
        return json;
    }

    @Override
    public String toString() {
        return json;
    }
}
