package com.chaos.web.reactive.client;

import java.util.Objects;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import reactor.core.publisher.Mono;

/**
 * 为集群内部 {@code WebClient} 调用附加服务令牌。
 *
 * <p>请求已有 {@code Authorization} 时不覆盖；没有可用令牌时原样发送；获取令牌失败时调用失败，不降级为匿名请求。
 * 只应挂载到 {@code @LoadBalanced} 构建器，避免把令牌发往外部域名。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ReactiveServiceTokenExchangeFilterFunction implements ExchangeFilterFunction {

    private final ReactiveServiceTokenProvider tokenProvider;

    /**
     * 创建服务令牌过滤器。
     *
     * @param tokenProvider 令牌来源
     */
    public ReactiveServiceTokenExchangeFilterFunction(ReactiveServiceTokenProvider tokenProvider) {
        this.tokenProvider = Objects.requireNonNull(tokenProvider, "tokenProvider must not be null");
    }

    @Override
    public Mono<ClientResponse> filter(ClientRequest request, ExchangeFunction next) {
        if (request.headers().containsHeader(HttpHeaders.AUTHORIZATION)) {
            return next.exchange(request);
        }
        return tokenProvider.token()
                .filter(token -> !token.isBlank())
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .flatMap(token -> token.isEmpty()
                        ? next.exchange(request)
                        : exchangeWithToken(request, next, token.get()));
    }

    private Mono<ClientResponse> exchangeWithToken(ClientRequest request, ExchangeFunction next, String token) {
        ClientRequest authorized = ClientRequest.from(request)
                .headers(headers -> headers.setBearerAuth(token))
                .build();
        return next.exchange(authorized).doOnNext(response -> {
            if (response.statusCode().isSameCodeAs(HttpStatus.UNAUTHORIZED)) {
                tokenProvider.invalidate(token);
            }
        });
    }
}
