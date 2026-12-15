package com.chaos.mybatis.crypto;

import com.chaos.core.annotation.Beta;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 加密字段盲索引自动计算声明注解。
 *
 * <p>标注在实体类的盲索引列属性上并指定 {@link #sourceField()} 明文属性名后，
 * {@link BlindIndexMybatisInterceptor} 在执行 {@code INSERT} 与 {@code UPDATE} 前会自动读取明文属性值并调用
 * {@link FieldEncryptor#blindIndex(String)} 写入该字段，免去业务层手工维护盲索引的样板代码与遗漏风险。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface BlindIndex {

    /**
     * 同一实体（或其父类）上的源明文字段名（例如 {@code "mobile"}、{@code "idCard"}）。
     *
     * @return 源明文字段名
     */
    String sourceField();
}
