package com.chaos.ai.support;

import java.time.Duration;
import java.util.Optional;

/**
 * 等待确认的工具调用存储。
 *
 * @author Michael
 * @since 4.4.0
 */
public interface ToolConfirmationStore {

    /**
     * 保存，{@code ttl} 后自动失效。
     */
    void save(ToolConfirmation confirmation, Duration ttl);

    /**
     * 查询，不存在或已过期时为空。
     */
    Optional<ToolConfirmation> find(String id);

    /**
     * 原子删除。并发确认同一编号时只有一个调用方得到 {@code true}，由它执行。
     */
    boolean remove(String id);
}
