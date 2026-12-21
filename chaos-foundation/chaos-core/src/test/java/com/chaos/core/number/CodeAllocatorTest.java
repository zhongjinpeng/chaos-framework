package com.chaos.core.number;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/**
 * {@link CodeAllocator} 单元测试。
 */
class CodeAllocatorTest {

    @Test
    void shouldSkipOccupiedCodesUntilFirstAvailable() {
        AtomicLong sequence = new AtomicLong(0);
        Set<String> occupied = Set.of("TPL1", "TPL2");

        Optional<String> allocated = CodeAllocator.allocate(
                sequence::incrementAndGet, 5, value -> "TPL" + value, occupied::contains);

        assertEquals(Optional.of("TPL3"), allocated);
    }

    @Test
    void shouldReturnEmptyWhenAttemptsExhausted() {
        AtomicLong sequence = new AtomicLong(0);

        Optional<String> allocated = CodeAllocator.allocate(
                sequence::incrementAndGet, 3, value -> "TPL" + value, candidate -> true);

        assertTrue(allocated.isEmpty());
        assertEquals(3L, sequence.get());
    }

    @Test
    void shouldRejectNonPositiveAttempts() {
        assertThrows(IllegalArgumentException.class,
                () -> CodeAllocator.allocate(() -> 1L, 0, value -> "TPL" + value, candidate -> false));
        assertThrows(IllegalArgumentException.class,
                () -> CodeAllocator.allocate(() -> 1L, -1, value -> "TPL" + value, candidate -> false));
    }
}
