package com.chaos.core.number;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.chaos.core.metrics.ChaosMetrics;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link BusinessNumberGenerator} 单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class BusinessNumberGeneratorTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    private final InMemorySequenceStore store = new InMemorySequenceStore();

    private final List<BusinessNumberRule> rules = List.of(
            new BusinessNumberRule("order", "ORD", "yyyyMMdd", 6, BusinessNumberRule.ResetPeriod.DAILY, true),
            new BusinessNumberRule("contract", "HT-", "", 3, BusinessNumberRule.ResetPeriod.NEVER, false));

    @Test
    void shouldFormatAndResetDailyPerTenantInConfiguredZone() {
        // UTC 16:30 已是上海次日 00:30：日期与周期按配置时区计算。
        BusinessNumberGenerator day1 = generator(Instant.parse("2026-12-05T15:59:00Z"));
        BusinessNumberGenerator day2 = generator(Instant.parse("2026-12-05T16:30:00Z"));

        assertEquals("ORD20261205000001", day1.next("order", "t1"));
        assertEquals("ORD20261205000002", day1.next("order", "t1"));
        assertEquals("ORD20261205000001", day1.next("order", "t2"));
        assertEquals("ORD20261206000001", day2.next("order", "t1"));
    }

    @Test
    void shouldGrowBeyondLengthInsteadOfWrapping() {
        BusinessNumberGenerator generator = generator(Instant.parse("2026-12-05T00:00:00Z"));
        for (int i = 1; i < 1000; i++) {
            generator.next("contract", null);
        }

        assertEquals("HT-1000", generator.next("contract", null));
    }

    @Test
    void shouldRejectUnknownRuleAndMissingTenant() {
        BusinessNumberGenerator generator = generator(Instant.parse("2026-12-05T00:00:00Z"));

        assertThrows(IllegalArgumentException.class, () -> generator.next("missing", "t1"));
        assertThrows(IllegalStateException.class, () -> generator.next("order", ""));
        assertThrows(IllegalArgumentException.class, () -> new BusinessNumberRule("bad code", "", "", 6,
                BusinessNumberRule.ResetPeriod.NEVER, false));
    }

    @Test
    void shouldCountGeneratedNumbersAndStoreFailuresPerRule() {
        List<String> recorded = new ArrayList<>();
        ChaosMetrics metrics = (name, tags) -> recorded.add(name + String.join(",", tags));
        SequenceStore failing = (key, ttl) -> {
            throw new IllegalStateException("redis down");
        };
        Clock clock = Clock.fixed(Instant.parse("2026-12-05T00:00:00Z"), ZoneOffset.UTC);

        new BusinessNumberGenerator(rules, store, clock, SHANGHAI, metrics).next("contract", null);
        BusinessNumberGenerator broken = new BusinessNumberGenerator(rules, failing, clock, SHANGHAI, metrics);
        assertThrows(IllegalStateException.class, () -> broken.next("contract", null));
        assertThrows(IllegalArgumentException.class, () -> broken.next("unknown", null));

        // 未配置的规则不计数：rule 标签只会是配置中的有限取值
        assertEquals(List.of("chaos.number.generatedrule,contract,outcome,success",
                "chaos.number.generatedrule,contract,outcome,failure"), recorded);
    }

    private BusinessNumberGenerator generator(Instant now) {
        return new BusinessNumberGenerator(rules, store, Clock.fixed(now, ZoneOffset.UTC), SHANGHAI);
    }
}
