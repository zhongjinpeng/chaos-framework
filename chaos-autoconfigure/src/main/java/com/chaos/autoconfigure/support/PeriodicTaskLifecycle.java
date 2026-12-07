package com.chaos.autoconfigure.support;

import com.chaos.core.schedule.PeriodicTask;
import java.util.Objects;
import org.springframework.context.SmartLifecycle;

/**
 * 把框架周期任务（{@link PeriodicTask}）接入 Spring 生命周期：容器启动后开始，关闭时停止。
 *
 * @author Michael
 * @since 1.0.0
 */
public class PeriodicTaskLifecycle implements SmartLifecycle {

    private final PeriodicTask task;

    /**
     * 创建生命周期适配器。
     *
     * @param task 周期任务
     */
    public PeriodicTaskLifecycle(PeriodicTask task) {
        this.task = Objects.requireNonNull(task, "task must not be null");
    }

    @Override
    public void start() {
        task.start();
    }

    @Override
    public void stop() {
        task.stop();
    }

    @Override
    public boolean isRunning() {
        return task.running();
    }

    /**
     * 返回周期任务。
     *
     * @return 任务
     */
    public PeriodicTask task() {
        return task;
    }
}
