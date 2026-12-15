package com.chaos.web.reactive.push;

import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.exception.ChaosException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.push.PushMessage;
import com.chaos.core.push.PushTicketStore;
import com.chaos.web.reactive.filter.ReactiveErrorResponseWriter;
import com.chaos.web.reactive.filter.ReactiveRequestContext;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * WebFlux SSE 推送入口，接口契约与 Servlet 栈一致：{@code POST /api/push/tickets} 签发一次性票据，
 * {@code GET /api/push/connect} 建立连接。
 *
 * @author Michael
 * @since 1.0.0
 */
@RestController
@RequestMapping("/api/push")
public class ReactivePushController {

    private final ReactiveSseConnectionRegistry registry;

    private final PushTicketStore ticketStore;

    private final Duration ticketTtl;

    private final ReactivePushReplayHandler replayHandler;

    /**
     * 创建推送入口。
     *
     * @param registry 连接登记表
     * @param ticketStore 一次性票据存储
     * @param ticketTtl 票据有效期
     * @param replayHandler 断线补发回调，可为 {@code null}
     */
    public ReactivePushController(ReactiveSseConnectionRegistry registry, PushTicketStore ticketStore,
            Duration ticketTtl, ReactivePushReplayHandler replayHandler) {
        this.registry = Objects.requireNonNull(registry, "registry must not be null");
        this.ticketStore = Objects.requireNonNull(ticketStore, "ticketStore must not be null");
        this.ticketTtl = Objects.requireNonNull(ticketTtl, "ticketTtl must not be null");
        this.replayHandler = replayHandler;
    }

    /**
     * 为当前已认证用户签发一次性连接票据。
     *
     * @return 票据与过期时间
     */
    @PostMapping(path = "/tickets", produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<Ticket> issueTicket() {
        return currentUser()
                .switchIfEmpty(Mono.error(() -> new ChaosException(
                        CommonErrorCode.UNAUTHORIZED, "SSE ticket issuance requires authentication")))
                .flatMap(user -> Mono.fromCallable(() ->
                                ticketStore.issue(user.tenantId(), user.userId(), ticketTtl))
                        .subscribeOn(Schedulers.boundedElastic()))
                .map(ticket -> new Ticket(ticket.ticket(), ticket.expiresAt()));
    }

    /**
     * 建立 SSE 连接。浏览器 {@code EventSource} 只接受事件流，拒绝时直接写出 JSON 错误，不经过内容协商。
     *
     * @param lastEventId 断线重连携带的最后事件 ID
     * @param exchange 当前请求
     * @return 事件流；已写出错误响应时为空
     */
    @GetMapping(path = "/connect", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Mono<ResponseEntity<Flux<ServerSentEvent<String>>>> connect(
            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId,
            ServerWebExchange exchange) {
        return currentUser()
                .map(user -> registry.isFull() ? Attempt.FULL : new Attempt(user))
                .defaultIfEmpty(Attempt.ANONYMOUS)
                .flatMap(attempt -> {
                    if (attempt == Attempt.ANONYMOUS) {
                        return ReactiveErrorResponseWriter.write(
                                exchange, HttpStatus.UNAUTHORIZED, CommonErrorCode.UNAUTHORIZED).then(Mono.empty());
                    }
                    if (attempt == Attempt.FULL) {
                        return ReactiveErrorResponseWriter.write(
                                exchange, HttpStatus.TOO_MANY_REQUESTS, CommonErrorCode.TOO_MANY_REQUESTS)
                                .then(Mono.empty());
                    }
                    RequestContextSnapshot user = attempt.user;
                    Flux<PushMessage> missed = replayHandler == null || lastEventId == null || lastEventId.isBlank()
                            ? Flux.empty()
                            : replayHandler.replay(user.tenantId(), user.userId(), lastEventId.trim());
                    return Mono.just(ResponseEntity.ok()
                            .contentType(MediaType.TEXT_EVENT_STREAM)
                            .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                            .header("X-Accel-Buffering", "no")
                            .body(registry.connect(user.tenantId(), user.userId(), missed)));
                });
    }

    private static Mono<RequestContextSnapshot> currentUser() {
        return ReactiveRequestContext.current().filter(snapshot -> !snapshot.userId().isBlank());
    }

    /**
     * 一次性连接票据响应。
     *
     * @param ticket 票据，只能用于一次连接
     * @param expiresAt 过期时间
     */
    public record Ticket(String ticket, Instant expiresAt) {
    }

    private static final class Attempt {

        private static final Attempt ANONYMOUS = new Attempt(null);

        private static final Attempt FULL = new Attempt(null);

        private final RequestContextSnapshot user;

        private Attempt(RequestContextSnapshot user) {
            this.user = user;
        }
    }
}
