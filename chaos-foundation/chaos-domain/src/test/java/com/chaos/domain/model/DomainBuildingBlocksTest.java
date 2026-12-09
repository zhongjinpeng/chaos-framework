package com.chaos.domain.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.chaos.core.result.PageQuery;
import com.chaos.core.result.PageResult;
import com.chaos.domain.specification.Specification;
import com.chaos.domain.support.DomainTexts;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * DDD 战术建模基类、规约模式、分页计算与 Unicode 文本校验单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class DomainBuildingBlocksTest {

    @Test
    void shouldCompareEntitiesByIdentityAndPullDomainEventsOnce() {
        SampleAggregate first = new SampleAggregate(100L, 50);
        SampleAggregate sameId = new SampleAggregate(100L, 999);
        SampleAggregate otherId = new SampleAggregate(200L, 50);

        assertEquals(first, sameId);
        assertEquals(first.hashCode(), sameId.hashCode());
        assertNotEquals(first, otherId);

        first.recordSampleEvent();
        first.assignVersion(1L);
        assertEquals(1L, first.version());
        List<DomainEvent> pulled = first.pullDomainEvents();
        assertEquals(1, pulled.size());
        assertTrue(first.domainEvents().isEmpty());
    }

    /**
     * 新建实体先放入哈希集合、持久化后才分配 ID，哈希值不能因此改变，否则集合再也找不到它。
     */
    @Test
    void shouldKeepHashCodeStableWhenIdentityIsAssignedLater() {
        LateIdEntity entity = new LateIdEntity();
        Set<LateIdEntity> set = new HashSet<>();
        set.add(entity);

        entity.id = 42L;

        assertTrue(set.contains(entity));
        assertTrue(set.remove(entity));
        LateIdEntity sameId = new LateIdEntity();
        sameId.id = 42L;
        assertEquals(entity, sameId);
        assertEquals(entity.hashCode(), sameId.hashCode());
        assertNotEquals(new LateIdEntity(), new LateIdEntity());
    }

    @Test
    void shouldComposeSpecificationsAndCalculatePages() {
        Specification<Integer> positive = v -> v > 0;
        Specification<Integer> even = v -> v % 2 == 0;
        Specification<Integer> positiveOdd = positive.and(even.not());

        assertTrue(positiveOdd.isSatisfiedBy(3));
        assertFalse(positiveOdd.isSatisfiedBy(4));
        assertFalse(positiveOdd.isSatisfiedBy(-3));

        PageResult<String> page = new PageResult<>(List.of("a", "b"), 5, 1, 2);
        assertEquals(3L, page.totalPages());
        assertTrue(page.hasNext());
        assertFalse(PageResult.empty(new PageQuery(1, 20)).hasNext());

        // 2 个代理对 Emoji 仅占 2 个 Unicode 码点，但 UTF-16 length 为 4
        String twoEmojis = "\uD83D\uDE00\uD83D\uDE80";
        assertEquals(twoEmojis, DomainTexts.requireText(twoEmojis, 2, "表情", IllegalArgumentException::new));
    }

    private static final class LateIdEntity extends Entity<Long> {
        private Long id;

        @Override
        public Long id() {
            return id;
        }
    }

    private static final class SampleAggregate extends AggregateRoot<Long> {
        private final Long id;
        private final int amount;

        private SampleAggregate(Long id, int amount) {
            this.id = id;
            this.amount = amount;
        }

        @Override
        public Long id() {
            return id;
        }

        void recordSampleEvent() {
            registerEvent(new SampleEvent("evt-1", String.valueOf(id), Instant.now()));
        }
    }

    private record SampleEvent(String eventId, String aggregateId, Instant occurredAt) implements DomainEvent {
    }
}
