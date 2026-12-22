package com.chaos.core.metrics;

/**
 * 框架治理指标名与标签名。
 *
 * <p>命名遵循 Micrometer 约定：点分小写，计数器以动作的过去分词结尾。
 * 所有指标都带 {@code framework=chaos} 公共标签（由 chaos-application-starter 的 MeterRegistryCustomizer 添加）。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ChaosMeterNames {

    /**
     * 被限流拒绝的请求数。标签：{@link #TAG_SOURCE}（web / gateway）、{@link #TAG_DIMENSION}。
     */
    public static final String RATE_LIMIT_REJECTED = "chaos.ratelimit.rejected";

    /**
     * 限流器调用失败数（Redis 不可用等）。标签：{@link #TAG_SOURCE}、{@link #TAG_OUTCOME}（fail-open / fail-closed）。
     */
    public static final String RATE_LIMIT_ERRORS = "chaos.ratelimit.errors";

    /**
     * 被幂等拒绝的重复请求数（首次请求仍在执行中，无快照可回放）。标签：{@link #TAG_SOURCE}（web / web-reactive）。
     */
    public static final String IDEMPOTENT_REJECTED = "chaos.idempotent.rejected";

    /**
     * 命中响应回放的重复请求数。标签：{@link #TAG_SOURCE}（web）。
     */
    public static final String IDEMPOTENT_REPLAYED = "chaos.idempotent.replayed";

    /**
     * 保存响应快照失败或被跳过的次数。标签：{@link #TAG_REASON}（too-large / streaming / async / error）。
     */
    public static final String IDEMPOTENT_RECORD_SKIPPED = "chaos.idempotent.record.skipped";

    /**
     * 租户准入被拒次数。标签：{@link #TAG_SOURCE}、{@link #TAG_REASON}（租户状态或 missing）。
     */
    public static final String TENANT_DENIED = "chaos.tenant.denied";

    /**
     * 权限校验被拒次数。标签：{@link #TAG_SOURCE}（permission / data-scope / require-access / gateway）。
     */
    public static final String SECURITY_ACCESS_DENIED = "chaos.security.access.denied";

    /**
     * 认证失败次数。标签：{@link #TAG_SOURCE}（gateway / resource-server）、{@link #TAG_REASON}。
     */
    public static final String SECURITY_AUTH_FAILED = "chaos.security.auth.failed";

    /**
     * token 撤销检查命中次数（token 已被拉黑）。标签：{@link #TAG_SOURCE}（gateway / resource-server）。
     */
    public static final String SECURITY_TOKEN_REVOKED = "chaos.security.token.revoked";

    /**
     * opaque token introspection 缓存访问次数。标签：{@link #TAG_OUTCOME}（hit / miss）。
     */
    public static final String SECURITY_INTROSPECTION_CACHE = "chaos.security.introspection.cache";

    /**
     * 分布式锁获取次数。标签：{@link #TAG_OUTCOME}（acquired / contended / interrupted）。
     */
    public static final String LOCK_ACQUIRE = "chaos.lock.acquire";

    /**
     * 两级缓存读取次数。标签：{@code cache}（缓存名）、{@link #TAG_OUTCOME}（l1_hit / l2_hit / miss）。
     */
    public static final String CACHE_GETS = "chaos.cache.gets";

    /**
     * outbox 消息派发次数。标签：{@link #TAG_OUTCOME}（sent / retry / dead）。
     */
    public static final String MQ_OUTBOX_DISPATCHED = "chaos.mq.outbox.dispatched";

    /**
     * outbox 待派发消息数（gauge，由自动装配注册）。
     */
    public static final String MQ_OUTBOX_PENDING = "chaos.mq.outbox.pending";

    /**
     * outbox 死信消息存量数（gauge，由自动装配注册）。
     */
    public static final String MQ_OUTBOX_DEAD_LETTER = "chaos.mq.outbox.dead.letter";

    /**
     * 审计事件投递次数。标签：{@link #TAG_OUTCOME}（queued / published / failed / dropped）。
     */
    public static final String AUDIT_EVENTS = "chaos.audit.events";

    /**
     * 状态机转换次数。标签：{@link #TAG_OUTCOME}（completed / invalid / guard-rejected / action-error）。
     */
    public static final String PROCESS_STATE_TRANSITIONS = "chaos.process.state.transitions";

    /**
     * 流程实例启动次数。标签：{@link #TAG_OUTCOME}（started / replayed / conflict）。
     */
    public static final String PROCESS_INSTANCES_STARTED = "chaos.process.instances.started";

    /**
     * 流程任务领取次数。标签：{@link #TAG_OUTCOME}（claimed / conflict / forbidden）。
     */
    public static final String PROCESS_TASKS_CLAIMED = "chaos.process.tasks.claimed";

    /**
     * 流程任务完成次数。标签：{@link #TAG_OUTCOME}（completed / replayed / conflict）。
     */
    public static final String PROCESS_TASKS_COMPLETED = "chaos.process.tasks.completed";

    /**
     * Saga 执行结果次数。标签：{@code saga}、{@link #TAG_OUTCOME}（completed / compensated / compensation_failed / taken_over）。
     */
    public static final String PROCESS_SAGA_EXECUTIONS = "chaos.process.saga.executions";

    /**
     * Saga 崩溃恢复次数。标签：{@code saga}、{@link #TAG_OUTCOME}（compensated / compensation_failed / definition_missing）。
     */
    public static final String PROCESS_SAGA_RECOVERIES = "chaos.process.saga.recoveries";

    /**
     * 异步文件任务结束次数，标签 {@code type}（任务类型）与 {@code outcome}（succeeded / failed / error / rejected）。
     */
    public static final String FILE_TASKS = "chaos.file.tasks";

    /**
     * 通知发送次数，标签 {@code channel} 与 {@code outcome}（sent / failed）。
     */
    public static final String NOTIFICATIONS = "chaos.notifications";

    /**
     * 业务单号生成次数，标签 {@code rule} 与 {@code outcome}（success / failure）。
     */
    public static final String NUMBERS_GENERATED = "chaos.number.generated";

    /**
     * 当前实例上的 SSE 连接数（gauge）。
     */
    public static final String PUSH_CONNECTIONS = "chaos.push.connections";

    /**
     * SSE 推送丢弃的消息数。标签：{@link #TAG_REASON}（queue-full：慢客户端单连接待发队列已满；
     * rejected：投递线程池拒绝）。
     */
    public static final String PUSH_DROPPED = "chaos.push.dropped";

    /**
     * 熔断与舱壁调用决策次数。标签：{@link #TAG_SOURCE}（gateway / feign / http-client）、
     * {@link #TAG_OUTCOME}（success / failure / circuit-open / bulkhead-full / timeout）。
     */
    public static final String RESILIENCE_CALLS = "chaos.resilience.calls";

    /**
     * 断路器状态切换次数。标签：{@link #TAG_SOURCE}、{@link #TAG_OUTCOME}（目标状态名，小写）。
     */
    public static final String RESILIENCE_STATE_TRANSITIONS = "chaos.resilience.state.transitions";

    /**
     * MyBatis 慢 SQL 触发次数。标签：{@code command}（SELECT / INSERT / UPDATE / DELETE）。
     */
    public static final String MYBATIS_SLOW_SQL = "chaos.mybatis.slow.sql";

    /**
     * 模型调用次数（每次实际发往厂商的调用，回退时每次尝试各计一次）。标签：{@code model}（逻辑名称）、
     * {@code provider}、{@code outcome}（success / failure / cancelled）、{@code error}（错误码，成功时为 none）。
     */
    public static final String AI_CALLS = "chaos.ai.calls";

    /**
     * 模型调用耗时（timer）。标签：{@code model}、{@code provider}、{@code outcome}。
     */
    public static final String AI_CALL_DURATION = "chaos.ai.call.duration";

    /**
     * 模型 token 用量。标签：{@code model}、{@code provider}、{@code type}（input / output / cache_read）。
     */
    public static final String AI_TOKENS = "chaos.ai.tokens";

    /**
     * AI 模型调用估算费用，标签 model、provider、currency、prompt；只有配置了模型单价时才有。
     */
    public static final String AI_COST = "chaos.ai.cost";

    /**
     * HTTP 服务端请求指标名（Spring Boot 内置，列在这里便于统一引用）。
     */
    public static final String HTTP_SERVER_REQUESTS = "http.server.requests";

    /**
     * 产生该事件的组件。
     */
    public static final String TAG_SOURCE = "source";

    /**
     * 结果。
     */
    public static final String TAG_OUTCOME = "outcome";

    /**
     * 原因。取值必须来自有限枚举，不得使用异常消息等自由文本。
     */
    public static final String TAG_REASON = "reason";

    /**
     * 限流维度（ip / user / tenant / path / route）。
     */
    public static final String TAG_DIMENSION = "dimension";

    private ChaosMeterNames() {
    }
}
