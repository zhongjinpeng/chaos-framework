package com.chaos.process;

import java.time.Instant;
import java.util.Map;

/**
 * 流程实例快照。
 *
 * @param id 实例 ID
 * @param tenantId 租户
 * @param processCode 流程编码
 * @param definitionVersion 启动时使用的定义版本；实例运行期间不受新版本影响
 * @param sharedDefinition 是否使用共享定义（定义的租户为 {@code null}）；否则使用本租户的定义
 * @param businessType 业务类型
 * @param businessId 业务单据 ID；同一业务对象同一流程同时只能有一个未结束的实例
 * @param businessKey 业务展示键（如单号），可为 {@code null}
 * @param variables 流程变量：启动与办理时传入，网关条件与会签审批人从这里读取
 * @param startedBy 发起人
 * @param status 状态
 * @param endNodeKey 到达的结束节点，未完成时为 {@code null}
 * @param endReason 取消原因，或撤回说明
 * @param startedAt 发起时间
 * @param endedAt 结束时间
 * @param version 版本号；实例上的每次操作都会递增，用于串行化同一实例上的并发操作
 * @author Michael
 * @since 1.0.0
 */
public record ProcessInstance(
        String id,
        String tenantId,
        String processCode,
        int definitionVersion,
        boolean sharedDefinition,
        String businessType,
        String businessId,
        String businessKey,
        Map<String, Object> variables,
        String startedBy,
        ProcessInstanceStatus status,
        String endNodeKey,
        String endReason,
        Instant startedAt,
        Instant endedAt,
        long version) {

    /**
     * 复制变量。
     */
    public ProcessInstance {
        variables = variables == null ? Map.of() : Map.copyOf(variables);
    }
}
