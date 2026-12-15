package com.chaos.process;

import com.chaos.core.annotation.Beta;
import java.util.Map;

/**
 * 服务任务：流程到达 {@link ProcessNodeType#SERVICE_TASK} 节点时同步执行，用于自动计算、调用业务接口等无需人工的步骤。
 *
 * <p>在流程操作的同一事务中执行：抛出异常会让触发它的操作（发起或办理）整体失败并回滚。
 * 远程调用等耗时或可能失败的动作不要放在这里，应在流程事件监听器中发出集成事件异步处理。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public interface ProcessServiceTask {

    /**
     * 名称，对应节点的 {@link ProcessNode#serviceTask()}。
     *
     * @return 名称
     */
    String name();

    /**
     * 执行。
     *
     * @param instance 当前实例（只读）
     * @param variables 可写的流程变量，修改后写回实例
     */
    void execute(ProcessInstance instance, Map<String, Object> variables);
}
