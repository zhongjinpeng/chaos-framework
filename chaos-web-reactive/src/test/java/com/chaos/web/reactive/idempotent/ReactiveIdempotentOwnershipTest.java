package com.chaos.web.reactive.idempotent;

import static org.assertj.core.api.Assertions.assertThat;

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
}
