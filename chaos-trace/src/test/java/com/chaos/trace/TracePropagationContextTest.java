package com.chaos.trace;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * 入站传播上下文的来源与成员数限制测试。
 */
class TracePropagationContextTest {

    @Test
    void untrustedPeersCannotInjectTraceStateOrBaggage() {
        TracePropagationContext untrusted =
                TracePropagationContext.inbound(null, "vendor=state", "role=admin", false);
        TracePropagationContext trusted =
                TracePropagationContext.inbound(null, "vendor=state", "role=admin", true);

        assertThat(untrusted.traceStateValue()).isEmpty();
        assertThat(untrusted.baggageValue()).isEmpty();
        assertThat(trusted.traceStateValue()).contains("vendor=state");
        assertThat(trusted.baggageValue()).contains("role=admin");
    }

    @Test
    void tooManyMembersAreDroppedInsteadOfTruncated() {
        String baggageAtLimit = members(TracePropagationContext.MAX_BAGGAGE_MEMBERS);
        String baggageOverLimit = members(TracePropagationContext.MAX_BAGGAGE_MEMBERS + 1);
        String traceStateOverLimit = members(TracePropagationContext.MAX_TRACE_STATE_MEMBERS + 1);

        assertThat(new TracePropagationContext(null, "", baggageAtLimit).baggageValue()).contains(baggageAtLimit);
        assertThat(new TracePropagationContext(null, "", baggageOverLimit).baggageValue()).isEmpty();
        assertThat(new TracePropagationContext(null, traceStateOverLimit, "").traceStateValue()).isEmpty();
    }

    private static String members(int count) {
        return IntStream.range(0, count).mapToObj(i -> "k" + i + "=v").collect(Collectors.joining(","));
    }
}
