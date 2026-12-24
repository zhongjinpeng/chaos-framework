package com.chaos.audit.operation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.audit.AuditAttributeKeys;
import com.chaos.audit.AuditEvent;
import com.chaos.audit.AuditOutcome;
import com.chaos.core.change.DataChange;
import com.chaos.core.change.DataChangeRecorder;
import com.chaos.core.context.RequestContext;
import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;

/**
 * {@link OperationLogInterceptor} 测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class OperationLogInterceptorTest {

    private final List<AuditEvent> events = new ArrayList<>();

    private OrderOperations orderOperations;

    @BeforeEach
    void setUp() {
        ProxyFactory factory = new ProxyFactory(new OrderOperations());
        factory.setProxyTargetClass(true);
        factory.addAdvisor(new OperationLogAdvisor(new OperationLogInterceptor(events::add, Object::toString)));
        orderOperations = (OrderOperations) factory.getProxy();
        RequestContext.setTenantId("tenant-a");
        RequestContext.setUserId("1001");
    }

    @AfterEach
    void tearDown() {
        RequestContext.clear();
    }

    @Test
    void shouldRecordSuccessWithRenderedDescriptionAndChanges() {
        orderOperations.cancel(new CancelCommand("A-1", "买错了"));

        AuditEvent event = events.getFirst();
        assertThat(event.action()).isEqualTo("operation.order.cancel");
        assertThat(event.outcome()).isEqualTo(AuditOutcome.SUCCESS);
        assertThat(event.principalId()).isEqualTo("1001");
        assertThat(event.tenantId()).isEqualTo("tenant-a");
        assertThat(event.attributes())
                .containsEntry(AuditAttributeKeys.DESCRIPTION, "取消订单 A-1，原因：买错了")
                .containsEntry(AuditAttributeKeys.MODULE, "order")
                .containsEntry(AuditAttributeKeys.TARGET_TYPE, "order")
                .containsEntry(AuditAttributeKeys.TARGET_ID, "A-1")
                .containsKey(AuditAttributeKeys.DURATION_MS);
        assertThat(event.attributes().get(AuditAttributeKeys.CHANGES)).contains("status").contains("CANCELED");
        assertThat(DataChangeRecorder.active()).isFalse();
    }

    @Test
    void shouldRecordBusinessRejectionMessageButHideTechnicalErrors() {
        assertThatThrownBy(() -> orderOperations.pay("A-2", true)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> orderOperations.pay("A-3", false)).isInstanceOf(IllegalStateException.class);

        assertThat(events.get(0).outcome()).isEqualTo(AuditOutcome.FAILURE);
        // 业务异常消息里的手机号等长数字串要打码，reason 不经过属性脱敏器。
        assertThat(events.get(0).reason()).isEqualTo("余额不足，手机号 138****5678");
        assertThat(events.get(1).reason()).isEqualTo("IllegalStateException");
        assertThat(events.get(1).reason()).doesNotContain("10.0.0.8");
        assertThat(events.get(1).attributes()).containsEntry(AuditAttributeKeys.ERROR_TYPE,
                IllegalStateException.class.getName());
    }

    @Test
    void templateShouldNotAllowTypeReferences() {
        orderOperations.dangerous("x");

        assertThat(events.getFirst().attributes().get(AuditAttributeKeys.DESCRIPTION))
                .isEqualTo("#{T(java.lang.System).exit(1)}");
    }

    @Test
    void resultTemplateShouldRenderReturnValueAndTolerateFailure() {
        orderOperations.create("A-9", false);
        assertThatThrownBy(() -> orderOperations.create("A-10", true)).isInstanceOf(BizException.class);

        // 与代码生成器生成的 "新增xx #{#result?.id()}" 同一写法：失败时 result 为 null，不应导致求值失败
        assertThat(events.get(0).attributes()).containsEntry(AuditAttributeKeys.DESCRIPTION, "新增订单 A-9");
        assertThat(events.get(1).attributes()).containsEntry(AuditAttributeKeys.DESCRIPTION, "新增订单");
        // 失败时没有返回值，不能把模板原文当成对象标识
        assertThat(events.get(0).attributes()).containsEntry(AuditAttributeKeys.TARGET_ID, "A-9");
        assertThat(events.get(1).attributes()).doesNotContainKey(AuditAttributeKeys.TARGET_ID);
    }

    @Test
    void shouldMarkChangesTruncatedAttributeWithoutCorruptingChangesPayload() {
        orderOperations.bulkUpdate();

        AuditEvent event = events.getFirst();
        assertThat(event.attributes())
                .containsEntry(AuditAttributeKeys.CHANGES_TRUNCATED, "true");
        assertThat(event.attributes().get(AuditAttributeKeys.CHANGES))
                .doesNotContain("(truncated)");
    }

    @Test
    void shouldCapTemplateCacheAtMaxSizeAndStillEvaluateUncachedTemplates() {
        OperationLogInterceptor interceptor = new OperationLogInterceptor(events::add, Object::toString);
        for (int i = 0; i < OperationLogInterceptor.MAX_CACHED_TEMPLATES + 50; i++) {
            assertThat(interceptor.resolveTemplate("操作模板-" + i + "-#{1 + 1}")).isNotNull();
        }

        assertThat(interceptor.cachedTemplateCount()).isEqualTo(OperationLogInterceptor.MAX_CACHED_TEMPLATES);
    }

    record CancelCommand(String orderNo, String reason) {
    }

    record OrderView(String orderNo) {
    }

    static class OrderOperations {

        @OperationLog(module = "order", action = "cancel",
                description = "取消订单 #{#command.orderNo()}，原因：#{#command.reason()}",
                targetType = "order", targetId = "#{#command.orderNo()}")
        public void cancel(CancelCommand command) {
            DataChangeRecorder.record(new DataChange("订单", command.orderNo(), DataChange.Type.UPDATE,
                    List.of(new DataChange.FieldChange("status", "CREATED", "CANCELED"))));
        }

        @OperationLog(module = "order", action = "pay", description = "支付订单 #{#orderNo}")
        public void pay(String orderNo, boolean business) {
            if (business) {
                throw new BizException(CommonErrorCode.BAD_REQUEST, "余额不足，手机号 13812345678");
            }
            throw new IllegalStateException("connection refused 10.0.0.8");
        }

        @OperationLog(module = "order", action = "create", description = "新增订单 #{#result?.orderNo()}",
                targetType = "order", targetId = "#{#result.orderNo()}")
        public OrderView create(String orderNo, boolean rejected) {
            if (rejected) {
                throw new BizException(CommonErrorCode.BAD_REQUEST, "重复下单");
            }
            return new OrderView(orderNo);
        }

        @OperationLog(module = "order", action = "dangerous", description = "#{T(java.lang.System).exit(1)}")
        public void dangerous(String value) {
        }

        @OperationLog(module = "order", action = "bulkUpdate", description = "批量更新")
        public void bulkUpdate() {
            for (int i = 0; i <= DataChangeRecorder.MAX_CHANGES + 2; i++) {
                DataChangeRecorder.record(new DataChange("订单", String.valueOf(i), DataChange.Type.UPDATE,
                        List.of(new DataChange.FieldChange("status", "A", "B"))));
            }
        }
    }
}
