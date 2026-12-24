package com.chaos.audit.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.chaos.audit.AuditEvent;
import com.chaos.audit.AuditOutcome;
import com.chaos.core.ops.OpsAuditEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 运维操作记录到审计事件的转换。
 */
class AuditEventOpsAuditRecorderTest {

    /**
     * 接受的操作发布 SUCCESS，被拒绝的操作发布 DENIED，参数与端点写入审计属性。
     */
    @Test
    void shouldPublishOpsOperationAsAuditEvent() {
        List<AuditEvent> published = new ArrayList<>();
        AuditEventOpsAuditRecorder recorder = new AuditEventOpsAuditRecorder(published::add);

        recorder.record(new OpsAuditEvent("chaosMqOutboxOps", "replay", true, "1001", "t1", Map.of("replayed", "3")));
        recorder.record(new OpsAuditEvent("chaosMqOutboxOps", "purge", false, null, null, Map.of()));

        assertThat(published).hasSize(2);
        AuditEvent replay = published.get(0);
        assertThat(replay.action()).isEqualTo("ops.chaosMqOutboxOps.replay");
        assertThat(replay.outcome()).isEqualTo(AuditOutcome.SUCCESS);
        assertThat(replay.principalId()).isEqualTo("1001");
        assertThat(replay.tenantId()).isEqualTo("t1");
        assertThat(replay.attributes()).containsEntry("replayed", "3").containsEntry("endpoint", "chaosMqOutboxOps");
        assertThat(published.get(1).outcome()).isEqualTo(AuditOutcome.DENIED);
        assertThat(published.get(1).principalId()).isEqualTo("unknown");
    }

    /**
     * 延迟获取不到发布器时不发布也不报错。
     */
    @Test
    void shouldSkipWhenPublisherUnavailable() {
        AuditEventOpsAuditRecorder recorder = AuditEventOpsAuditRecorder.lazy(() -> null);

        assertThatCode(() -> recorder.record(
                new OpsAuditEvent("chaosProcessOps", "purge", true, "1001", "", Map.of()))).doesNotThrowAnyException();
    }
}
