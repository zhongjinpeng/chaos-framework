package com.chaos.core.dict;

import com.chaos.core.annotation.Beta;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标注字段取值是某个字典的编码；序列化为 JSON 时在其后追加 {@code <字段名>Label} 字段输出字典文案。
 *
 * <p>例如 {@code @Dict("order_status") String status} 输出 {@code "status":"PAID","statusLabel":"已支付"}。
 * 编码在字典中不存在时 Label 为 {@code null}。由 chaos-web 的 Jackson 模块处理，只影响响应 JSON，不影响入参。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD, ElementType.METHOD, ElementType.RECORD_COMPONENT})
public @interface Dict {

    /**
     * 字典类型，如 {@code order_status}。
     *
     * @return 字典类型
     */
    String value();
}
