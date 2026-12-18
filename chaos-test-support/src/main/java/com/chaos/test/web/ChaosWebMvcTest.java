package com.chaos.test.web;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.core.annotation.AliasFor;
import org.springframework.test.context.TestPropertySource;

/**
 * 面向 Chaos Spring Boot 4.2 Web MVC 切片测试的组合注解。
 *
 * <p>默认包装 {@link WebMvcTest}、{@link AutoConfigureMockMvc @AutoConfigureMockMvc(addFilters = false)}，
 * 并通过 {@code spring.autoconfigure.exclude} 自动排除资源服务器安全自动装配
 * （{@code OAuth2ResourceServerAutoConfiguration} 与
 * {@code OAuth2ResourceServerWebSecurityAutoConfiguration}），
 * 避免仅验证 Controller 路由、参数校验、OpenAPI 或响应结构的切片测试因缺少 {@code JwtDecoder} /
 * {@code OpaqueTokenIntrospector} Bean 而启动失败。</p>
 *
 * <p>需要同时验证 Spring Security 过滤器链与 {@code ChaosMockMvcSecurity} 登录态时，可显式设置
 * {@code addFilters = true} 或直接使用原生 {@link WebMvcTest}。</p>
 *
 * @author Michael
 * @since 4.3.0
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
@WebMvcTest
@AutoConfigureMockMvc(addFilters = false)
@TestPropertySource(properties = {
        "spring.autoconfigure.exclude="
                + "org.springframework.boot.security.oauth2.server.resource.autoconfigure."
                + "OAuth2ResourceServerAutoConfiguration,"
                + "org.springframework.boot.security.oauth2.server.resource.autoconfigure.web."
                + "OAuth2ResourceServerWebSecurityAutoConfiguration"
})
public @interface ChaosWebMvcTest {

    /**
     * 等价于 {@link WebMvcTest#value()}。
     */
    @AliasFor(annotation = WebMvcTest.class, attribute = "value")
    Class<?>[] value() default {};

    /**
     * 等价于 {@link WebMvcTest#controllers()}。
     */
    @AliasFor(annotation = WebMvcTest.class, attribute = "controllers")
    Class<?>[] controllers() default {};

    /**
     * 等价于 {@link WebMvcTest#properties()}。
     */
    @AliasFor(annotation = WebMvcTest.class, attribute = "properties")
    String[] properties() default {};

    /**
     * 等价于 {@link WebMvcTest#excludeAutoConfiguration()}。
     */
    @AliasFor(annotation = WebMvcTest.class, attribute = "excludeAutoConfiguration")
    Class<?>[] excludeAutoConfiguration() default {};

    /**
     * 等价于 {@link AutoConfigureMockMvc#addFilters()}，默认关闭以简化纯 MVC 切片测试。
     */
    @AliasFor(annotation = AutoConfigureMockMvc.class, attribute = "addFilters")
    boolean addFilters() default false;
}
