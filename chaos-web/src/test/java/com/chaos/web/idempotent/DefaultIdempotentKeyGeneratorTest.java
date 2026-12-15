package com.chaos.web.idempotent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * 默认幂等 key 生成策略测试。
 */
class DefaultIdempotentKeyGeneratorTest {

    private final DefaultIdempotentKeyGenerator generator = new DefaultIdempotentKeyGenerator();

    @Test
    void shouldIsolateRequestKeyByTenantAndUser() {
        String userA = generator.generate(context("", "k-1", "tenant-a", "user-a"));
        String userB = generator.generate(context("", "k-1", "tenant-a", "user-b"));
        String tenantB = generator.generate(context("", "k-1", "tenant-b", "user-a"));

        assertNotEquals(userA, userB);
        assertNotEquals(userA, tenantB);
        assertEquals("idem:POST:/orders:t=tenant-a:u=user-a:k-1", userA);
    }

    @Test
    void fixedKeyShouldAlsoBeScoped() {
        assertNotEquals(
                generator.generate(context("create-order", "", "t", "u1")),
                generator.generate(context("create-order", "", "t", "u2"))
        );
    }

    @Test
    void shouldAppendPayloadDigestWhenEnabledAndOmitWhenDisabled() {
        DefaultIdempotentKeyGenerator withDigest = new DefaultIdempotentKeyGenerator(true);
        DefaultIdempotentKeyGenerator withoutDigest = new DefaultIdempotentKeyGenerator(false);

        IdempotentKeyContext p1 = new IdempotentKeyContext("", "k-1", "POST", "/orders", "tr", "t", "u", "amount=100");
        IdempotentKeyContext p2 = new IdempotentKeyContext("", "k-1", "POST", "/orders", "tr", "t", "u", "amount=200");

        String k1 = withDigest.generate(p1);
        String k2 = withDigest.generate(p2);
        assertTrue(k1.startsWith("idem:POST:/orders:t=t:u=u:k-1:d="));
        assertNotEquals(k1, k2);
        assertEquals("idem:POST:/orders:t=t:u=u:k-1", withoutDigest.generate(p1));
    }

    @Test
    void shouldReturnBlankWhenNoKeyProvided() {
        assertEquals("", generator.generate(context("", "", "t", "u")));
    }

    @Test
    void shouldRejectIllegalRequestKey() {
        assertEquals("", generator.generate(context("", "a".repeat(129), "t", "u")));
        assertEquals("", generator.generate(context("", "k 1", "t", "u")));
        assertEquals("", generator.generate(context("", "k\n1", "t", "u")));
    }

    private static IdempotentKeyContext context(String fixedKey, String requestKey, String tenantId, String userId) {
        return new IdempotentKeyContext(fixedKey, requestKey, "POST", "/orders", "trace-1", tenantId, userId);
    }
}
