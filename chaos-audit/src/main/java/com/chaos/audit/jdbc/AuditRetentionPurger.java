package com.chaos.audit.jdbc;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;

/**
 * 删除过期审计事件：分批删除早于保留期的记录，直到没有过期数据或达到单轮上限。由自动装配按间隔周期调用。
 *
 * <p>合规要求长期保留时，先归档到对象存储或日志平台，再设置保留期。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class AuditRetentionPurger {

    private static final int MAX_BATCHES_PER_ROUND = 100;

    private final JdbcAuditEventRepository repository;

    private final Duration retention;

    private final int batchSize;

    private final Clock clock;

    /**
     * 创建清理器。
     *
     * @param repository 审计仓储
     * @param retention 保留期
     * @param batchSize 每批删除条数
     * @param clock 时钟
     */
    public AuditRetentionPurger(JdbcAuditEventRepository repository, Duration retention, int batchSize, Clock clock) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        this.retention = Objects.requireNonNull(retention, "retention must not be null");
        this.batchSize = Math.max(batchSize, 1);
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /**
     * 执行一轮清理。
     *
     * @return 删除条数
     */
    public int purgeOnce() {
        int deleted = 0;
        for (int batch = 0; batch < MAX_BATCHES_PER_ROUND; batch++) {
            int count = repository.deleteBefore(clock.instant().minus(retention), batchSize);
            deleted += count;
            if (count < batchSize) {
                break;
            }
        }
        return deleted;
    }
}
