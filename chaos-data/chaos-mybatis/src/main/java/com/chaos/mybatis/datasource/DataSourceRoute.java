package com.chaos.mybatis.datasource;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明式动态多数据源路由注解。
 *
 * <p>可标注在应用服务/仓储类或具体方法上，方法级优先于类级。配合 {@link DataSourceRouteAdvisor}
 * 在 {@code @Transactional} 切面<strong>外层</strong>完成数据源键压栈与出栈，确保连接池开启连接前拿到目标数据源。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface DataSourceRoute {

    /**
     * 目标数据源逻辑标识（例如 {@code "primary"}、{@code "replica"}、{@code "analytics"}）。
     *
     * @return 数据源路由键
     */
    String value();
}
