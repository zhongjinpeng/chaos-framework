package com.chaos.mybatis.id;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class SnowflakeIdGeneratorTest {
    @Test
    void bothEntryPointsAndConcurrentCallsShareOneSequence() {
        var generator = new SnowflakeIdGenerator(7, 3);
        var ids = ConcurrentHashMap.<Long>newKeySet();
        IntStream.range(0, 20000).parallel().forEach(i -> {
            long id = i % 2 == 0 ? generator.nextId() : generator.nextId(new Object());
            assertThat(ids.add(id)).isTrue();
            assertThat((id >> 12) & 31).isEqualTo(7);
            assertThat((id >> 17) & 31).isEqualTo(3);
        });
        assertThat(ids).hasSize(20000);
        var other = new SnowflakeIdGenerator(8, 3);
        assertThat(ids).doesNotContain(other.nextId());
    }

    @Test
    void invalidNodesAreRejectedAndCustomStrategyIsUsedDirectly() {
        assertThatThrownBy(() -> new SnowflakeIdGenerator(32, 0)).isInstanceOf(com.baomidou.mybatisplus.core.exceptions.MybatisPlusException.class);
        assertThatThrownBy(() -> new SnowflakeIdGenerator(0, -1)).isInstanceOf(com.baomidou.mybatisplus.core.exceptions.MybatisPlusException.class);
        assertThat(new MybatisIdentifierGeneratorAdapter(() -> 9007199254740993L).nextId(null))
                .isEqualTo(9007199254740993L);
    }

    @Test
    void leasedNodeShouldFollowLeaseAndRefuseAfterLoss() {
        var lease = new MutableLease(5, 2);
        var generator = new SnowflakeIdGenerator(lease);

        assertThat(generator.isLeasedNode()).isTrue();
        assertThat(generator.isAutoAssignedNode()).isFalse();
        assertThat(generator.isLeaseHealthy()).isTrue();
        assertThat((generator.nextId() >> 12) & 31).isEqualTo(5);

        lease.workerId = 6;
        assertThat((generator.nextId() >> 12) & 31).isEqualTo(6);

        lease.valid = false;
        assertThat(generator.isLeaseHealthy()).isFalse();
        assertThatThrownBy(generator::nextId).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("worker=6");
        generator.close();
        assertThat(lease.closed).isTrue();
    }

    @Test
    void autoAssignedAndFixedNodesShouldReportTheirMode() {
        var auto = new SnowflakeIdGenerator();
        var fixed = new SnowflakeIdGenerator(1, 1);

        assertThat(auto.isAutoAssignedNode()).isTrue();
        assertThat(auto.isLeasedNode()).isFalse();
        assertThat(auto.isLeaseHealthy()).isTrue();
        assertThat(auto.nextId()).isPositive();
        assertThat(fixed.isAutoAssignedNode()).isFalse();
        fixed.close();
    }

    private static final class MutableLease implements com.chaos.core.id.SnowflakeNodeLease {

        private volatile long workerId;

        private final long datacenterId;

        private volatile boolean valid = true;

        private volatile boolean closed;

        private MutableLease(long workerId, long datacenterId) {
            this.workerId = workerId;
            this.datacenterId = datacenterId;
        }

        @Override
        public long workerId() {
            return workerId;
        }

        @Override
        public long datacenterId() {
            return datacenterId;
        }

        @Override
        public boolean isValid() {
            return valid;
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
