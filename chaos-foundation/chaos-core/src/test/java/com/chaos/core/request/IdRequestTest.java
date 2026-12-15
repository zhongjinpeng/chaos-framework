package com.chaos.core.request;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/**
 * {@link IdRequest} 测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class IdRequestTest {

    @Test
    void shouldCarryId() {
        assertEquals(7L, new IdRequest<>(7L).id());
    }

    @Test
    void shouldRejectNullId() {
        assertThrows(IllegalArgumentException.class, () -> new IdRequest<Long>(null));
    }
}
