package com.chaos.core.sensitive;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 字段级数据脱敏声明注解。
 *
 * <p>标注于响应 VO / DTO / Record 组件字段上时，Web 层统一 JSON 序列化器与日志脱敏工具会自动按
 * {@link SensitiveStrategy} 对敏感数据进行掩码处理，避免手机号、身份证号、邮箱、银行卡号或密钥明文出域。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD, ElementType.RECORD_COMPONENT, ElementType.METHOD})
public @interface Sensitive {

    /**
     * 脱敏策略，默认使用 {@link SensitiveStrategy#SECRET} 全掩码。
     *
     * @return 脱敏策略枚举
     */
    SensitiveStrategy value() default SensitiveStrategy.SECRET;

    /**
     * 当 {@link #value()} 为 {@link SensitiveStrategy#CUSTOM} 时生效：保留的前缀字符数。
     *
     * @return 保留前缀长度
     */
    int prefixKeep() default 2;

    /**
     * 当 {@link #value()} 为 {@link SensitiveStrategy#CUSTOM} 时生效：保留的后缀字符数。
     *
     * @return 保留后缀长度
     */
    int suffixKeep() default 2;

    /**
     * 掩码替换字符，默认 {@code '*'}。
     *
     * @return 掩码字符
     */
    char maskChar() default '*';
}
