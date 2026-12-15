package com.chaos.web.reactive.push;

import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.push.PushTicket;
import com.chaos.core.push.PushTicketStore;
import com.chaos.web.reactive.filter.ReactiveErrorResponseWriter;
import com.chaos.web.reactive.filter.ReactiveRequestContext;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 用一次性票据为 {@code GET /api/push/connect?ticket=...} 建立身份，位于 Bearer 认证之前。
 *
 * <p>请求已带 {@code Authorization} 时不消费票据。票据无效返回 401，存储不可用返回 503。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ReactivePushTicketWebFilter implements WebFilter, Ordered {

    /**
     * 位于限流（{@code +10}）之后、Bearer 认证（{@code +12}）之前。
     */
    public static final int FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 11;

    private static final String CONNECT_PATH = "/api/push/connect";

    private static final Logger log = LoggerFactory.getLogger(ReactivePushTicketWebFilter.class);

    private final PushTicketStore ticketStore;

    /**
     * 创建票据过滤器。
     *
     * @param ticketStore 一次性票据存储
     */
    public ReactivePushTicketWebFilter(PushTicketStore ticketStore) {
        this.ticketStore = Objects.requireNonNull(ticketStore, "ticketStore must not be null");
    }

    @Override
    public int getOrder() {
        return FILTER_ORDER;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String ticket = exchange.getRequest().getQueryParams().getFirst("ticket");
        if (ticket == null || ticket.isBlank()
                || !HttpMethod.GET.equals(exchange.getRequest().getMethod())
                || !CONNECT_PATH.equals(exchange.getRequest().getPath().pathWithinApplication().value())
                || exchange.getRequest().getHeaders().containsHeader(HttpHeaders.AUTHORIZATION)) {
            return chain.filter(exchange);
        }
        return Mono.fromCallable(() -> new Lookup(ticketStore.consume(ticket.trim()), false))
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorResume(ex -> {
                    log.error("SSE ticket store unavailable", ex);
                    return Mono.just(new Lookup(Optional.empty(), true));
                })
                .flatMap(lookup -> {
                    if (lookup.failed()) {
                        return ReactiveErrorResponseWriter.write(
                                exchange, HttpStatus.SERVICE_UNAVAILABLE, CommonErrorCode.SERVICE_UNAVAILABLE);
                    }
                    return lookup.ticket().isEmpty()
                            ? ReactiveErrorResponseWriter.write(
                                    exchange, HttpStatus.UNAUTHORIZED, CommonErrorCode.UNAUTHORIZED)
                            : proceed(exchange, chain, lookup.ticket().get());
                });
    }

    private static Mono<Void> proceed(ServerWebExchange exchange, WebFilterChain chain, PushTicket ticket) {
        RequestContextSnapshot base = ReactiveRequestContext.fromExchange(exchange);
        RequestContextSnapshot updated = (base == null ? RequestContextSnapshot.empty() : base)
                .withUserId(ticket.userId())
                .withTenantId(ticket.tenantId());
        ReactiveRequestContext.putInExchange(exchange, updated);
        exchange.getAttributes().put(ReactiveRequestContext.PRE_AUTHENTICATED_ATTRIBUTE, Boolean.TRUE);
        return chain.filter(exchange)
                .contextWrite(context -> context.put(RequestContextSnapshot.class, updated));
    }

    private record Lookup(Optional<PushTicket> ticket, boolean failed) {
    }
}
