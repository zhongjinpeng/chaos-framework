package com.chaos.web.reactive.security;

import com.chaos.security.api.auth.LoginUser;
import java.util.Optional;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * WebFlux 响应式认证主体读取工具。
 *
 * <p>供响应式控制器与应用层从 Reactor {@code Context} 或 {@link ServerWebExchange} 属性中获取当前登录用户
 * {@link LoginUser}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ReactiveSecurityContext {

    /**
     * {@link ServerWebExchange} 属性中保存当前认证主体的键。
     */
    public static final String LOGIN_USER_ATTRIBUTE = LoginUser.class.getName();

    private ReactiveSecurityContext() {
    }

    /**
     * 从当前 Reactor {@code Context} 获取已认证的 {@link LoginUser}。
     *
     * @return 当前认证用户 Mono；匿名请求时为空
     */
    public static Mono<LoginUser> currentUser() {
        return Mono.deferContextual(ctx -> ctx.hasKey(LoginUser.class)
                ? Mono.just(ctx.get(LoginUser.class))
                : Mono.empty());
    }

    /**
     * 从 {@link ServerWebExchange} 属性读取已认证的 {@link LoginUser}。
     *
     * @param exchange 当前请求交换对象
     * @return 已认证用户 Optional
     */
    public static Optional<LoginUser> fromExchange(ServerWebExchange exchange) {
        if (exchange == null) {
            return Optional.empty();
        }
        Object attr = exchange.getAttribute(LOGIN_USER_ATTRIBUTE);
        return attr instanceof LoginUser user ? Optional.of(user) : Optional.empty();
    }
}
