package com.chaos.ai.support;

import com.chaos.ai.AiErrorCode;
import com.chaos.ai.AiException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Objects;

/**
 * 按自然日的 token 配额：分别限制每个租户、每个用户一天可用的 token 总量（输入加输出）。
 *
 * <ul>
 *     <li>调用前检查已用量，达到上限时抛出 {@link AiErrorCode#AI_QUOTA_RATE_LIMITED}；调用成功后按实际用量累加。
 *     因此最后一次调用可能略超上限，这是按实际用量计费的代价。</li>
 *     <li>没有租户或用户上下文的调用（例如后台任务）不受对应维度限制。</li>
 *     <li>计数存储出错时放行并记录告警：配额用于控制成本，不应因为存储故障让 AI 功能整体不可用。</li>
 * </ul>
 *
 * @author Michael
 * @since 4.1.0
 */
public final class TokenQuota {

    private static final System.Logger LOGGER = System.getLogger(TokenQuota.class.getName());
    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;
    private static final Duration KEY_TTL = Duration.ofHours(48);

    private final TokenUsageStore store;
    private final TokenQuotaLimits limits;
    private final String keyPrefix;
    private final Clock clock;
    private final ZoneId zone;

    /**
     * @param store             计数存储
     * @param tenantDailyTokens 每个租户每天的 token 上限，{@code null} 表示不限
     * @param userDailyTokens   每个用户每天的 token 上限，{@code null} 表示不限
     * @param keyPrefix         计数 key 前缀
     * @param clock             时钟
     * @param zone              划分自然日的时区
     */
    public TokenQuota(TokenUsageStore store, Long tenantDailyTokens, Long userDailyTokens, String keyPrefix,
                      Clock clock, ZoneId zone) {
        this(store, fixed(tenantDailyTokens, userDailyTokens), keyPrefix, clock, zone);
    }

    /**
     * @param store     计数存储
     * @param limits    上限的来源，可以按租户不同，也可以随时变化
     * @param keyPrefix 计数 key 前缀
     * @param clock     时钟
     * @param zone      划分自然日的时区
     * @since 4.4.0
     */
    public TokenQuota(TokenUsageStore store, TokenQuotaLimits limits, String keyPrefix, Clock clock, ZoneId zone) {
        this.store = Objects.requireNonNull(store, "store");
        this.limits = Objects.requireNonNull(limits, "limits");
        this.keyPrefix = Objects.requireNonNull(keyPrefix, "keyPrefix");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.zone = Objects.requireNonNull(zone, "zone");
    }

    /**
     * 当天的用量与上限，供页面展示。没有上限的维度不计数，用量为 0。
     *
     * @param tenantId 租户
     * @param userId   用户，{@code null} 表示只看租户
     * @throws RuntimeException 计数存储不可用
     * @since 4.4.0
     */
    public Usage usage(String tenantId, String userId) {
        LocalDate today = LocalDate.now(clock.withZone(zone));
        String day = today.format(DAY);
        TokenQuotaLimits.Limits current = limits(tenantId);
        return new Usage(used("tenant", tenantId, current.tenantDailyTokens(), day), current.tenantDailyTokens(),
                used("user", userId, current.userDailyTokens(), day), current.userDailyTokens(),
                today.plusDays(1).atStartOfDay(zone).toInstant());
    }

    /**
     * 当天的用量与上限。
     *
     * @param tenantTokens 租户已用
     * @param tenantLimit  租户上限，{@code null} 表示不限
     * @param userTokens   用户已用
     * @param userLimit    用户上限，{@code null} 表示不限
     * @param resetsAt     重新计数的时间
     * @since 4.4.0
     */
    public record Usage(long tenantTokens, Long tenantLimit, long userTokens, Long userLimit, Instant resetsAt) {
    }

    /**
     * 检查当前上下文是否还有额度。
     *
     * @throws AiException 额度已用完
     */
    void check(CallContext context, String provider) {
        String day = today();
        TokenQuotaLimits.Limits current = limits(context.tenantId());
        exceeded("tenant", context.tenantId(), current.tenantDailyTokens(), day, provider);
        exceeded("user", context.userId(), current.userDailyTokens(), day, provider);
    }

    /**
     * 记录一次调用的实际用量。
     */
    void record(CallContext context, long tokens) {
        if (tokens <= 0) {
            return;
        }
        String day = today();
        TokenQuotaLimits.Limits current = limits(context.tenantId());
        add("tenant", context.tenantId(), current.tenantDailyTokens(), day, tokens);
        add("user", context.userId(), current.userDailyTokens(), day, tokens);
    }

    private TokenQuotaLimits.Limits limits(String tenantId) {
        try {
            return limits.of(tenantId);
        } catch (RuntimeException e) {
            LOGGER.log(System.Logger.Level.WARNING, "token quota limits unavailable, allowing the call", e);
            return TokenQuotaLimits.Limits.NONE;
        }
    }

    private long used(String dimension, String id, Long limit, String day) {
        return limit == null || id == null ? 0 : store.get(key(dimension, id, day));
    }

    private void exceeded(String dimension, String id, Long limit, String day, String provider) {
        if (limit == null || id == null) {
            return;
        }
        long used;
        try {
            used = store.get(key(dimension, id, day));
        } catch (RuntimeException e) {
            LOGGER.log(System.Logger.Level.WARNING, "token quota store unavailable, allowing the call", e);
            return;
        }
        if (used >= limit) {
            throw new AiException(AiErrorCode.AI_QUOTA_RATE_LIMITED, provider, 0,
                    dimension + " daily token quota exhausted: used " + used + " of " + limit, null);
        }
    }

    private void add(String dimension, String id, Long limit, String day, long tokens) {
        if (limit == null || id == null) {
            return;
        }
        try {
            store.add(key(dimension, id, day), tokens, KEY_TTL);
        } catch (RuntimeException e) {
            LOGGER.log(System.Logger.Level.WARNING, "token quota store unavailable, usage not recorded", e);
        }
    }

    private String key(String dimension, String id, String day) {
        return keyPrefix + dimension + ":" + id + ":" + day;
    }

    private String today() {
        return LocalDate.now(clock.withZone(zone)).format(DAY);
    }

    private static TokenQuotaLimits fixed(Long tenantDailyTokens, Long userDailyTokens) {
        TokenQuotaLimits.Limits same = new TokenQuotaLimits.Limits(tenantDailyTokens, userDailyTokens);
        return tenantId -> same;
    }
}
