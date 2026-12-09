package com.chaos.web.reactive.idempotent;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.idempotent.IdempotentAcquisition;
import com.chaos.core.idempotent.support.InMemoryIdempotentRepository;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 响应式幂等仓储持有者语义测试。
 */
class ReactiveIdempotentOwnershipTest {

    @Test
    void shouldReleaseOnlyWithOwnerToken() {
        Duration ttl = Duration.ofMinutes(1);
        for (ReactiveIdempotentRepository repository : List.of(
                new InMemoryReactiveIdempotentRepository(10),
                new IdempotentRepositoryReactiveAdapter(new InMemoryIdempotentRepository(10)))) {
            String owner = repository.acquire("k", ttl).block();
            assertThat(owner).isNotBlank();
            assertThat(repository.acquire("k", ttl).block()).isNull();

            repository.release("k", "other-owner").block();
            assertThat(repository.acquire("k", ttl).block()).isNull();

            repository.release("k", owner).block();
            assertThat(repository.acquire("k", ttl).block()).isNotBlank();
        }
    }

    /**
     * 带指纹占位：内存实现与阻塞仓储桥接器都在一次原子操作中比较指纹，令牌可正常释放。
     */
    @Test
    void shouldCompareFingerprintAtomically() {
        Duration ttl = Duration.ofMinutes(1);
        for (ReactiveIdempotentRepository repository : List.of(
                new InMemoryReactiveIdempotentRepository(10),
                new IdempotentRepositoryReactiveAdapter(new InMemoryIdempotentRepository(10)))) {
            IdempotentAcquisition first = repository.acquire("fp", ttl, "aa").block();
            assertThat(first).isNotNull();
            assertThat(first.isAcquired()).isTrue();
            assertThat(repository.acquire("fp", ttl, "aa").block().outcome())
                    .isEqualTo(IdempotentAcquisition.Outcome.DUPLICATE);
            assertThat(repository.acquire("fp", ttl, "bb").block().outcome())
                    .isEqualTo(IdempotentAcquisition.Outcome.PAYLOAD_MISMATCH);

            repository.release("fp", first.ownerToken()).block();
            assertThat(repository.exists("fp").block()).isFalse();
            repository.save("marker", ttl).block();
            assertThat(repository.exists("marker").block()).isTrue();
        }
    }
}
