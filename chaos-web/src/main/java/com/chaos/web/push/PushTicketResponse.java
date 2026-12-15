package com.chaos.web.push;

import com.chaos.core.annotation.Beta;
import com.chaos.core.push.PushTicket;
import java.time.Instant;
import java.util.Objects;

/**
 * 短期一次性 SSE 连接票据签发响应。
 *
 * @param ticket 一次性连接票据，仅可用于一次 {@code GET /api/push/connect?ticket=...} 握手
 * @param expiresAt 票据过期时间
 * @author Michael
 * @since 1.0.0
 */
@Beta
public record PushTicketResponse(String ticket, Instant expiresAt) {

    /**
     * 校验响应字段非空。
     */
    public PushTicketResponse {
        if (ticket == null || ticket.isBlank()) {
            throw new IllegalArgumentException("ticket must not be blank");
        }
        Objects.requireNonNull(expiresAt, "expiresAt must not be null");
    }

    /**
     * 从领域票据转换对外响应模型。
     *
     * @param pushTicket 签发的短期票据
     * @return 对外响应对象
     */
    public static PushTicketResponse from(PushTicket pushTicket) {
        Objects.requireNonNull(pushTicket, "pushTicket must not be null");
        return new PushTicketResponse(pushTicket.ticket(), pushTicket.expiresAt());
    }
}
