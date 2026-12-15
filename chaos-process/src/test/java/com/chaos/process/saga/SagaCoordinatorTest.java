package com.chaos.process.saga;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link SagaCoordinator} 正向编排与逆向自动补偿单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class SagaCoordinatorTest {

    @Test
    void shouldCompensateFailedAndCompletedStepsInReverseOrderWhenStepFails() {
        List<String> journal = new ArrayList<>();
        SagaCoordinator coordinator = new SagaCoordinator();

        SagaStep<List<String>> reserveStock = step("reserve-stock",
                ctx -> ctx.add("do:stock"),
                ctx -> ctx.add("undo:stock"));
        SagaStep<List<String>> lockCoupon = step("lock-coupon",
                ctx -> ctx.add("do:coupon"),
                ctx -> ctx.add("undo:coupon"));
        SagaStep<List<String>> chargePayment = step("charge-payment",
                ctx -> {
                    throw new IllegalStateException("payment gateway timeout");
                },
                ctx -> ctx.add("undo:payment"));

        SagaExecutionResult result = coordinator.execute(
                "create-order-saga", List.of(reserveStock, lockCoupon, chargePayment), journal);

        assertThat(result.completed()).isFalse();
        assertThat(result.isCleanlyCompensated()).isTrue();
        assertThat(result.executedSteps()).containsExactly("reserve-stock", "lock-coupon");
        // 失败步骤可能已部分生效（如远程调用超时），与崩溃恢复一致先补偿失败步骤本身
        assertThat(result.compensatedSteps()).containsExactly("charge-payment", "lock-coupon", "reserve-stock");
        assertThat(journal).containsExactly("do:stock", "do:coupon", "undo:payment", "undo:coupon", "undo:stock");
    }

    @Test
    void shouldSkipFailedStepCompensationWhenStepOptsOut() {
        List<String> journal = new ArrayList<>();
        SagaStep<List<String>> reserveStock = step("reserve-stock",
                ctx -> ctx.add("do:stock"),
                ctx -> ctx.add("undo:stock"));
        SagaStep<List<String>> localWrite = new SagaStep<>() {
            @Override
            public String name() {
                return "local-write";
            }

            @Override
            public void execute(List<String> context) {
                throw new IllegalStateException("rolled back locally");
            }

            @Override
            public void compensate(List<String> context) {
                context.add("undo:local");
            }

            @Override
            public boolean compensateOnFailure() {
                return false;
            }
        };

        SagaExecutionResult result = new SagaCoordinator().execute("s", List.of(reserveStock, localWrite), journal);

        assertThat(result.compensatedSteps()).containsExactly("reserve-stock");
        assertThat(journal).containsExactly("do:stock", "undo:stock");
    }

    private static SagaStep<List<String>> step(
            String name,
            java.util.function.Consumer<List<String>> action,
            java.util.function.Consumer<List<String>> compensation) {
        return new SagaStep<>() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public void execute(List<String> context) {
                action.accept(context);
            }

            @Override
            public void compensate(List<String> context) {
                compensation.accept(context);
            }
        };
    }
}
