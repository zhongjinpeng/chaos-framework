package com.chaos.core.number;

import com.chaos.core.annotation.Beta;
import com.chaos.core.context.RequestContext;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 按规则生成业务单号，如 {@code next("order")} → {@code ORD20261205000123}。
 *
 * <p>计数器 key 为 {@code bizno:<规则>[:<租户>]:<周期>}，周期由重置规则决定（如每天 {@code 20261205}），
 * 因此跨天自动从 1 开始；日期按配置的时区计算，跨时区部署时所有实例必须使用同一时区。
 * 唯一性由 {@link SequenceStore} 的原子递增保证；单号连续性取决于实现（号段分配在重启后会跳号）。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public class BusinessNumberGenerator {

    private static final DateTimeFormatter MONTH_FORMATTER = DateTimeFormatter.ofPattern("yyyyMM");

    /**
     * 规则日期格式的解析缓存：DateTimeFormatter 不可变且线程安全，避免每次取号都重新解析模式串。
     */
    private static final Map<String, DateTimeFormatter> FORMATTERS = new ConcurrentHashMap<>();


    private final Map<String, BusinessNumberRule> rules;

    private final SequenceStore sequenceStore;

    private final Clock clock;

    private final ZoneId zone;

    private final ChaosMetrics metrics;

    /**
     * 创建生成器。
     *
     * @param rules 规则，编码不能重复
     * @param sequenceStore 计数器存储
     * @param clock 时钟
     * @param zone 计算日期与周期的时区
     */
    public BusinessNumberGenerator(List<BusinessNumberRule> rules, SequenceStore sequenceStore, Clock clock,
            ZoneId zone) {
        this(rules, sequenceStore, clock, zone, null);
    }

    /**
     * 创建带指标的生成器。
     *
     * @param rules 规则，编码不能重复
     * @param sequenceStore 计数器存储
     * @param clock 时钟
     * @param zone 计算日期与周期的时区
     * @param metrics 治理指标，可为 {@code null}
     */
    public BusinessNumberGenerator(List<BusinessNumberRule> rules, SequenceStore sequenceStore, Clock clock,
            ZoneId zone, ChaosMetrics metrics) {
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
        this.rules = rules.stream().collect(Collectors.toUnmodifiableMap(BusinessNumberRule::code, Function.identity()));
        this.sequenceStore = Objects.requireNonNull(sequenceStore, "sequenceStore must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.zone = Objects.requireNonNull(zone, "zone must not be null");
    }

    /**
     * 生成单号；按租户计数的规则使用当前请求的租户。
     *
     * @param ruleCode 规则编码
     * @return 单号
     */
    public String next(String ruleCode) {
        return next(ruleCode, RequestContext.tenantId());
    }

    /**
     * 为指定租户生成单号，用于没有请求上下文的场景（定时任务、MQ 消费）。
     *
     * @param ruleCode 规则编码
     * @param tenantId 租户；规则不按租户计数时忽略
     * @return 单号
     */
    public String next(String ruleCode, String tenantId) {
        BusinessNumberRule rule = rules.get(ruleCode);
        if (rule == null) {
            throw new IllegalArgumentException("business number rule is not configured: " + ruleCode
                    + "; configure chaos.number.rules." + ruleCode);
        }
        if (rule.tenantScoped() && (tenantId == null || tenantId.isBlank())) {
            throw new IllegalStateException("business number rule " + ruleCode
                    + " is tenant scoped but no tenant is present");
        }
        // 日期部分允许时分秒字段，按本地日期时间格式化；周期标识只取日期。
        LocalDateTime now = LocalDateTime.now(clock.withZone(zone));
        LocalDate today = now.toLocalDate();
        String datePart = rule.datePattern().isEmpty() ? ""
                : FORMATTERS.computeIfAbsent(rule.datePattern(), DateTimeFormatter::ofPattern).format(now);
        String key = "bizno:" + rule.code() + (rule.tenantScoped() ? ":" + tenantId : "") + ":" + period(rule, today);
        long sequence;
        try {
            sequence = sequenceStore.next(key, ttl(rule.reset()));
        } catch (RuntimeException ex) {
            metrics.increment(ChaosMeterNames.NUMBERS_GENERATED, "rule", rule.code(), ChaosMeterNames.TAG_OUTCOME,
                    "failure");
            throw ex;
        }
        metrics.increment(ChaosMeterNames.NUMBERS_GENERATED, "rule", rule.code(), ChaosMeterNames.TAG_OUTCOME,
                "success");
        return rule.prefix() + datePart + pad(sequence, rule.sequenceLength());
    }

    private static String period(BusinessNumberRule rule, LocalDate today) {
        return switch (rule.reset()) {
            case NEVER -> "all";
            case DAILY -> DateTimeFormatter.BASIC_ISO_DATE.format(today);
            case MONTHLY -> MONTH_FORMATTER.format(today);
            case YEARLY -> String.valueOf(today.getYear());
        };
    }

    private static Duration ttl(BusinessNumberRule.ResetPeriod reset) {
        return switch (reset) {
            case NEVER -> null;
            case DAILY -> Duration.ofDays(2);
            case MONTHLY -> Duration.ofDays(32);
            case YEARLY -> Duration.ofDays(367);
        };
    }

    private static String pad(long sequence, int length) {
        String digits = Long.toString(sequence);
        return digits.length() >= length ? digits : "0".repeat(length - digits.length()) + digits;
    }
}
