package com.chaos.audit.actuate;

import com.chaos.audit.AuditEventQuery;
import com.chaos.audit.AuditOutcome;
import com.chaos.audit.StoredAuditEvent;
import com.chaos.audit.jdbc.JdbcAuditEventRepository;
import com.chaos.core.result.PageQuery;
import com.chaos.core.result.PageResult;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.lang.Nullable;

/**
 * 审计事件运维查询 Actuator 端点（默认关闭，通过 {@code chaos.audit.jdbc.query-endpoint.enabled=true} 开启）。
 *
 * @author Michael
 * @since 1.0.0
 */
@Endpoint(id = "chaosAuditEvents")
public class AuditEventsEndpoint {

    private static final int DEFAULT_PAGE_SIZE = 20;

    private static final int MAX_PAGE_SIZE = 200;

    private final JdbcAuditEventRepository repository;

    /**
     * 创建审计查询端点。
     *
     * @param repository JDBC 审计仓储
     */
    public AuditEventsEndpoint(JdbcAuditEventRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
    }

    /**
     * 按租户、主体、动作前缀、结果和时间窗口分页查询审计记录。
     *
     * @param tenantId 租户标识，为空时跨租户查询
     * @param principalId 操作主体 ID
     * @param actionPrefix 审计动作前缀
     * @param outcome 执行结果（SUCCESS / FAILURE / DENIED）
     * @param from 起始时间（含）
     * @param to 截止时间（不含）
     * @param pageNo 页码，默认 1
     * @param pageSize 每页条数，默认 20，上限 200
     * @return 审计记录分页结果
     */
    @ReadOperation
    public PageResult<StoredAuditEvent> query(
            @Nullable String tenantId,
            @Nullable String principalId,
            @Nullable String actionPrefix,
            @Nullable String outcome,
            @Nullable Instant from,
            @Nullable Instant to,
            @Nullable Integer pageNo,
            @Nullable Integer pageSize) {
        AuditOutcome parsedOutcome = outcome == null || outcome.isBlank()
                ? null
                : AuditOutcome.valueOf(outcome.trim().toUpperCase(Locale.ROOT));
        int effectivePageNo = pageNo == null || pageNo < 1 ? 1 : pageNo;
        int effectivePageSize = pageSize == null || pageSize < 1
                ? DEFAULT_PAGE_SIZE
                : Math.min(pageSize, MAX_PAGE_SIZE);
        AuditEventQuery query = new AuditEventQuery(
                tenantId,
                principalId,
                actionPrefix,
                parsedOutcome,
                from,
                to,
                new PageQuery(effectivePageNo, effectivePageSize));
        return repository.findAcrossTenants(query);
    }
}
