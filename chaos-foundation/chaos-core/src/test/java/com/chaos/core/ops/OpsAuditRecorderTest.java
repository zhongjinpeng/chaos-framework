package com.chaos.core.ops;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 运维审计记录与出口的基础行为。
 */
class OpsAuditRecorderTest {

    /**
     * 审计记录补全未知操作人、丢弃空值，并拒绝空白的端点与操作名。
     */
    @Test
    void eventShouldNormalizeOperatorAndDropNullDetails() {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("limit", 10);
        details.put("reason", null);
        OpsAuditEvent event = OpsAuditEvent.ofCurrentRequest("chaosMqOutboxOps", "purge", false, details);

        assertEquals(OpsAuditEvent.UNKNOWN_OPERATOR, event.operator());
        assertEquals(Map.of("limit", "10"), event.details());
        assertFalse(event.accepted());
        assertThrows(IllegalArgumentException.class,
                () -> new OpsAuditEvent(" ", "purge", true, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new OpsAuditEvent("chaosMqOutboxOps", "", true, null, null, null));
    }

    /**
     * 审计出口抛出异常时不影响已完成的运维操作。
     */
    @Test
    void recordQuietlyShouldSwallowRecorderFailure() {
        OpsAuditEvent event = new OpsAuditEvent("chaosProcessOps", "retry", true, "1001", "t1", Map.of());
        List<OpsAuditEvent> recorded = new ArrayList<>();

        OpsAuditRecorder.recordQuietly(recorded::add, event);
        assertEquals(List.of(event), recorded);
        assertDoesNotThrow(() -> OpsAuditRecorder.recordQuietly(failed -> {
            throw new IllegalStateException("audit store down");
        }, event));
        assertDoesNotThrow(() -> OpsAuditRecorder.recordQuietly(null, event));
        assertDoesNotThrow(() -> OpsAuditRecorder.noop().record(event));
    }
}
