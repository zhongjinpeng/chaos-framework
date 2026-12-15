package com.chaos.core.number;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 单进程内存计数器，只用于开发和测试：重启后从 1 重新开始会产生重复单号，多实例之间也会重复。
 * 生产环境会被生产安全检查拒绝。
 *
 * @author Michael
 * @since 1.0.0
 */
public class InMemorySequenceStore implements SequenceStore {

    private final Map<String, AtomicLong> counters = new ConcurrentHashMap<>();

    @Override
    public long next(String key, Duration ttl) {
        return counters.computeIfAbsent(key, ignored -> new AtomicLong()).incrementAndGet();
    }
}
