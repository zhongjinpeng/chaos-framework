package com.chaos.mybatis.observability;

import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import java.time.Duration;
import java.util.Properties;
import org.apache.ibatis.cache.CacheKey;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Plugin;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * MyBatis 慢 SQL 实时监控与治理指标上报拦截器。
 *
 * <p>当单条 Mapper 语句执行耗时达到或超过配置阈值时，自动输出结构化 {@code WARN} 日志
 * （仅输出 Mapper 语句标识与归一化 SQL 骨架，不打印绑定参数明文以防敏感数据泄露）并累加慢查询指标。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Intercepts({
        @Signature(type = Executor.class, method = "update", args = {MappedStatement.class, Object.class}),
        @Signature(type = Executor.class, method = "query",
                args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class}),
        @Signature(type = Executor.class, method = "query",
                args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class,
                        CacheKey.class, BoundSql.class})
})
public class SlowSqlMybatisInterceptor implements Interceptor {

    public static final String METRIC_SLOW_SQL = ChaosMeterNames.MYBATIS_SLOW_SQL;

    private static final Logger log = LoggerFactory.getLogger(SlowSqlMybatisInterceptor.class);

    private final long thresholdNanos;

    private final long thresholdMillis;

    private final ChaosMetrics metrics;

    /**
     * 构造慢 SQL 监控拦截器。
     *
     * @param threshold 慢 SQL 耗时阈值
     * @param metrics 指标上报接口，为空时使用空实现
     */
    public SlowSqlMybatisInterceptor(Duration threshold, ChaosMetrics metrics) {
        Duration effective = threshold == null || threshold.isNegative() ? Duration.ofMillis(500) : threshold;
        this.thresholdNanos = effective.toNanos();
        this.thresholdMillis = effective.toMillis();
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
    }

    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        long start = System.nanoTime();
        try {
            return invocation.proceed();
        } finally {
            long elapsedNanos = System.nanoTime() - start;
            if (elapsedNanos >= thresholdNanos) {
                reportSlowSql(invocation, elapsedNanos / 1_000_000L);
            }
        }
    }

    private void reportSlowSql(Invocation invocation, long elapsedMs) {
        Object[] args = invocation.getArgs();
        MappedStatement ms = args != null && args.length > 0 && args[0] instanceof MappedStatement statement
                ? statement
                : null;
        String statementId = ms != null ? ms.getId() : "unknown";
        String commandType = ms != null && ms.getSqlCommandType() != null ? ms.getSqlCommandType().name() : "UNKNOWN";
        metrics.increment(METRIC_SLOW_SQL, "command", commandType);
        log.warn("Slow SQL detected: statementId={}, commandType={}, costMs={}, thresholdMs={}",
                statementId, commandType, elapsedMs, thresholdMillis);
    }

    @Override
    public Object plugin(Object target) {
        return target instanceof Executor ? Plugin.wrap(target, this) : target;
    }

    @Override
    public void setProperties(Properties properties) {
        // 由自动装配构造器统一注入配置
    }
}
