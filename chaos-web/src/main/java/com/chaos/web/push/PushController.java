package com.chaos.web.push;

import com.chaos.core.context.RequestContext;
import com.chaos.core.exception.ChaosException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.push.PushMessage;
import com.chaos.core.push.PushTicket;
import com.chaos.core.push.PushTicketStore;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * SSE 推送连接与短期票据入口。
 *
 * <ul>
 *     <li>{@code POST /api/push/tickets}：需通过常规 Bearer 认证，签发短期一次性连接票据；</li>
 *     <li>{@code GET /api/push/connect}：支持 Bearer 认证直连或携带 {@code ?ticket=...} 兑换身份建连，
 *     并支持通过 {@code Last-Event-ID} 请求头触发断线期间遗漏消息补发。</li>
 * </ul>
 *
 * <p>由 {@code chaos.web.push.enabled=true} 开启。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@RestController
@RequestMapping("/api/push")
public class PushController {

    private static final Duration DEFAULT_TICKET_TTL = Duration.ofSeconds(30);

    private final SseConnectionRegistry sseConnectionRegistry;

    private final PushTicketStore ticketStore;

    private final Duration ticketTtl;

    private final PushReplayHandler replayHandler;

    /**
     * 创建仅支持已认证上下文直连的连接入口（保留向后兼容构造器）。
     *
     * @param sseConnectionRegistry 连接登记表
     */
    public PushController(SseConnectionRegistry sseConnectionRegistry) {
        this(sseConnectionRegistry, null, DEFAULT_TICKET_TTL, null);
    }

    /**
     * 创建支持短期一次性连接票据签发与兑换的连接入口。
     *
     * @param sseConnectionRegistry 连接登记表
     * @param ticketStore 一次性票据存储，可为 {@code null}
     * @param ticketTtl 票据有效期
     */
    public PushController(
            SseConnectionRegistry sseConnectionRegistry,
            PushTicketStore ticketStore,
            Duration ticketTtl) {
        this(sseConnectionRegistry, ticketStore, ticketTtl, null);
    }

    /**
     * 创建完整配置的 SSE 推送控制器。
     *
     * @param sseConnectionRegistry 连接登记表
     * @param ticketStore 一次性票据存储，可为 {@code null}
     * @param ticketTtl 票据有效期
     * @param replayHandler 断线消息补发回调，可为 {@code null}
     */
    public PushController(
            SseConnectionRegistry sseConnectionRegistry,
            PushTicketStore ticketStore,
            Duration ticketTtl,
            PushReplayHandler replayHandler) {
        this.sseConnectionRegistry = Objects.requireNonNull(
                sseConnectionRegistry, "sseConnectionRegistry must not be null");
        this.ticketStore = ticketStore;
        this.ticketTtl = (ticketTtl == null || ticketTtl.isZero() || ticketTtl.isNegative())
                ? DEFAULT_TICKET_TTL
                : ticketTtl;
        this.replayHandler = replayHandler;
    }

    /**
     * 为当前已认证用户签发短期一次性 SSE 连接票据。
     *
     * @return 包含一次性票据与过期时间的响应
     */
    @PostMapping(path = "/tickets", produces = MediaType.APPLICATION_JSON_VALUE)
    public PushTicketResponse issueTicket() {
        String userId = RequestContext.userId();
        if (userId.isBlank()) {
            throw new ChaosException(CommonErrorCode.UNAUTHORIZED, "SSE ticket issuance requires authentication");
        }
        if (ticketStore == null) {
            throw new ChaosException(CommonErrorCode.SERVICE_UNAVAILABLE, "SSE push ticket store is not configured");
        }
        PushTicket issued = ticketStore.issue(RequestContext.tenantId(), userId, ticketTtl);
        return PushTicketResponse.from(issued);
    }

    /**
     * 兼容无参编程式调用的建连入口。
     *
     * @return SSE 连接
     */
    public SseEmitter connect() {
        return connect(null, null);
    }

    /**
     * 建立 SSE 长连接。
     *
     * @param ticket 可选一次性短期票据（未通过请求头完成认证时尝试消费该票据兑换身份）
     * @param lastEventId 浏览器断线重连携带的上次最后事件 ID，可为空
     * @return SSE 连接
     */
    @GetMapping(path = "/connect", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter connect(
            @RequestParam(value = "ticket", required = false) String ticket,
            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId) {
        String userId = RequestContext.userId();
        String tenantId = RequestContext.tenantId();
        if (userId.isBlank() && ticket != null && !ticket.isBlank() && ticketStore != null && !wasTicketAttemptedByFilter()) {
            Optional<PushTicket> consumed = ticketStore.consume(ticket.trim());
            if (consumed.isPresent()) {
                userId = consumed.get().userId();
                tenantId = consumed.get().tenantId();
            }
        }
        if (userId.isBlank()) {
            throw new ChaosException(CommonErrorCode.UNAUTHORIZED, "SSE connection requires authentication");
        }
        SseEmitter emitter = sseConnectionRegistry.connect(tenantId, userId);
        if (lastEventId != null && !lastEventId.isBlank() && replayHandler != null) {
            List<PushMessage> missed = replayHandler.replay(tenantId, userId, lastEventId.trim());
            if (missed != null && !missed.isEmpty()) {
                sseConnectionRegistry.replay(emitter, missed);
            }
        }
        return emitter;
    }

    private static boolean wasTicketAttemptedByFilter() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servletAttributes) {
            HttpServletRequest request = servletAttributes.getRequest();
            return Boolean.TRUE.equals(request.getAttribute(PushTicketAuthenticationFilter.TICKET_ATTEMPTED_ATTR));
        }
        return false;
    }
}
