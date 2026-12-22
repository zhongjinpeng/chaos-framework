package com.chaos.core.constant;

/**
 * 框架 JSON 序列化上下文属性名。
 *
 * @author Michael
 * @since 4.4.0
 */
public final class ChaosJsonAttributes {

    /**
     * 值为 {@code true} 时按原值输出：跳过 {@code @Sensitive} 脱敏、大 {@code Long} 转字符串与 {@code @Dict} Label。
     * 这些处理只面向 HTTP 响应，数据要落库或写入 Redis 再读回时必须跳过，否则原值不可恢复。
     */
    public static final String RAW_VALUES = "chaos.json.raw-values";

    private ChaosJsonAttributes() {
    }
}
