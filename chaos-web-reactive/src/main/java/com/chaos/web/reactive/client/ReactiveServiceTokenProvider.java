package com.chaos.web.reactive.client;

import reactor.core.publisher.Mono;

/**
 * 响应式服务间调用使用的短期令牌来源。
 *
 * <p>实现不得阻塞订阅线程；调用方只把令牌写入请求头，不记录日志。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface ReactiveServiceTokenProvider {

    /**
     * 获取当前令牌。
     *
     * @return 不含 {@code Bearer } 前缀的令牌；没有可用令牌时为空信号
     */
    Mono<String> token();

    /**
     * 下游以 401 拒绝该令牌时回调，带缓存的实现应丢弃它。
     *
     * @param token 被拒绝的令牌
     */
    default void invalidate(String token) {
    }
}
