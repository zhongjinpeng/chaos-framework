package com.chaos.ai.support;

import com.chaos.core.context.RequestContext;
import com.chaos.core.context.RequestContextSnapshot;

/**
 * 发起调用时的请求上下文。流式回调在 I/O 线程上执行，取不到调用方线程的上下文，因此在发起时捕获。
 *
 * @author Michael
 * @since 4.1.0
 */
record CallContext(String tenantId, String userId, String traceId) {

    static final CallContext EMPTY = new CallContext(null, null, null);

    static CallContext capture() {
        return RequestContext.current()
                .map(CallContext::of)
                .orElse(EMPTY);
    }

    private static CallContext of(RequestContextSnapshot snapshot) {
        return new CallContext(blankToNull(snapshot.tenantId()), blankToNull(snapshot.userId()),
                blankToNull(snapshot.traceId()));
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
