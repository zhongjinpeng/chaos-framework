package com.chaos.core.request;

/**
 * 按主键操作单个资源的请求体，用于删除与业务动作接口，如 {@code POST /api/orders/pay}。
 *
 * <p>开发规范禁止路径传参、写操作只用 {@code POST}，主键因此放在请求体中。各服务共用本类型，
 * 不为每个实体单独定义只含主键的请求类；{@code *-api} 契约模块同样可以引用。</p>
 *
 * <p>本模块不依赖 Jakarta Validation，主键非空在构造时校验：请求体缺少 {@code id} 时反序列化失败，
 * 由框架统一返回 400。</p>
 *
 * @param id 资源主键，不能为 {@code null}
 * @param <T> 主键类型，如 {@code Long}、{@code String}
 * @author Michael
 * @since 1.0.0
 */
public record IdRequest<T>(T id) {

    /**
     * 校验主键非空。
     *
     * @throws IllegalArgumentException 主键为 {@code null} 时抛出
     */
    public IdRequest {
        if (id == null) {
            throw new IllegalArgumentException("id must not be null");
        }
    }
}
