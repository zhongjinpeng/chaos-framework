package com.chaos.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.process.support.InMemoryProcessStore;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/**
 * 多实例并发注册同一流程定义版本：后插入一方撞上唯一键冲突时按“已注册”处理，内容不同仍报定义冲突。
 *
 * @author Michael
 * @since 1.0.0
 */
class DefaultProcessEngineRegisterTest {

    @Test
    void registerShouldTolerateConcurrentInsertOfSameDefinition() {
        InMemoryProcessStore delegate = new InMemoryProcessStore();
        delegate.insertDefinition(definition("review"));
        DefaultProcessEngine engine = new DefaultProcessEngine(racingStore(delegate), Clock.systemUTC(), null,
                List.of(), List.of());

        engine.register(definition("review"));

        assertThat(delegate.findDefinition(null, "doc", 1)).contains(definition("review"));
    }

    @Test
    void registerShouldReportConflictWhenConcurrentInsertHasDifferentContent() {
        InMemoryProcessStore delegate = new InMemoryProcessStore();
        delegate.insertDefinition(definition("review"));
        DefaultProcessEngine engine = new DefaultProcessEngine(racingStore(delegate), Clock.systemUTC(), null,
                List.of(), List.of());

        assertThatThrownBy(() -> engine.register(definition("audit")))
                .isInstanceOfSatisfying(ProcessException.class, ex -> assertThat(ex.errorCode())
                        .isEqualTo(ProcessErrorCode.PROCESS_DEFINITION_CONFLICT));
    }

    /**
     * 模拟并发：第一次查询看不到另一实例刚插入的定义，插入时撞上唯一键冲突。
     */
    private static ProcessStore racingStore(InMemoryProcessStore delegate) {
        AtomicBoolean firstLookup = new AtomicBoolean(true);
        return (ProcessStore) Proxy.newProxyInstance(ProcessStore.class.getClassLoader(),
                new Class<?>[] {ProcessStore.class}, (proxy, method, args) -> {
                    if (method.getName().equals("findDefinition") && firstLookup.getAndSet(false)) {
                        return Optional.empty();
                    }
                    if (method.getName().equals("insertDefinition")) {
                        throw new IllegalStateException("duplicate key chaos_process_definition");
                    }
                    try {
                        return method.invoke(delegate, args);
                    } catch (InvocationTargetException ex) {
                        throw ex.getCause();
                    }
                });
    }

    private static ProcessDefinition definition(String taskKey) {
        return new ProcessDefinition("doc", 1,
                List.of(ProcessNode.start("start"), ProcessNode.userTask(taskKey, Set.of(), Set.of("manager")),
                        ProcessNode.end("done")),
                List.of(new ProcessTransition("start", "START", taskKey),
                        new ProcessTransition(taskKey, "approve", "done")));
    }
}
