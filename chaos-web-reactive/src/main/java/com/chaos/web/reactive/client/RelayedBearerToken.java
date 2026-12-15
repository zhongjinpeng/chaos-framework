package com.chaos.web.reactive.client;

import java.util.Objects;
import reactor.core.publisher.Mono;

/**
 * 认证通过后保存在 Reactor {@code Context} 中、供出站调用透传的入站 Bearer 令牌。
 *
 * <p>使用独立类型作为 Context 键，并屏蔽 {@link #toString()}，避免令牌随 Context 打印进入日志。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class RelayedBearerToken {

    private final String value;

    /**
     * 创建待透传令牌。
     *
     * @param value 已通过认证的令牌，不含 {@code Bearer } 前缀
     */
    public RelayedBearerToken(String value) {
        this.value = Objects.requireNonNull(value, "value must not be null");
    }

    /**
     * 返回透传当前请求令牌的提供方；匿名请求、定时任务等没有入站令牌的场景返回空信号。
     *
     * @return 令牌透传提供方
     */
    public static ReactiveServiceTokenProvider provider() {
        return () -> Mono.deferContextual(context -> context.hasKey(RelayedBearerToken.class)
                ? Mono.just(context.get(RelayedBearerToken.class).value)
                : Mono.empty());
    }

    @Override
    public String toString() {
        return "RelayedBearerToken[******]";
    }
}
