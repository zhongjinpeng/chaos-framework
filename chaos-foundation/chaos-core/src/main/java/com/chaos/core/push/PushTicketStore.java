package com.chaos.core.push;

import com.chaos.core.annotation.Beta;
import java.time.Duration;
import java.util.Optional;

/**
 * SSE 连接一次性短期票据存储端口。
 *
 * <p>票据遵循单次消费语义：{@link #consume(String)} 成功后必须立即作废，防止重放。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public interface PushTicketStore {

    /**
     * 为当前已认证用户签发短期一次性连接票据。
     *
     * @param tenantId 租户标识，平台级用户可为空字符串
     * @param userId 用户标识，不能为空
     * @param ttl 有效期，必须为正数
     * @return 新签发的票据
     */
    PushTicket issue(String tenantId, String userId, Duration ttl);

    /**
     * 原子消费并作废票据。不存在、已消费或已过期时返回空。
     *
     * @param ticket 票据字符串
     * @return 有效票据对应的身份信息
     */
    Optional<PushTicket> consume(String ticket);
}
