package com.chaos.examples.crm.points.config;

import com.chaos.process.MultiInstance;
import com.chaos.process.ProcessDefinition;
import com.chaos.process.ProcessNode;
import com.chaos.process.ProcessTransition;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 大额积分发放审批流程定义（启动时由框架自动注册）。
 *
 * <pre>
 * 开始 → 按积分分流
 *          ├─ points > 5000 → 总监会签（服务端确定的全部总监同意才通过，任一驳回即驳回；申请人不参与）
 *          └─ 其他          → 经理审批（crm-manager 角色领取，24 小时未处理发出超时事件）
 *        → approved / rejected
 * </pre>
 *
 * @author Michael
 * @since 1.0.0
 */
@Configuration(proxyBeanMethods = false)
public class PointsApprovalProcess {

    /**
     * 流程编码。
     */
    public static final String CODE = "points-grant-approval";

    /**
     * 业务类型。
     */
    public static final String BUSINESS_TYPE = "POINTS_GRANT";

    /**
     * 通过的结束节点。
     */
    public static final String APPROVED = "approved";

    /**
     * 审批操作：同意。
     */
    public static final String APPROVE = "approve";

    /**
     * 审批操作：驳回。
     */
    public static final String REJECT = "reject";

    /**
     * 超过该积分数的申请走总监会签。
     */
    public static final int LARGE_GRANT_THRESHOLD = 5000;

    /**
     * 经理角色。
     */
    public static final String MANAGER_ROLE = "crm-manager";

    /**
     * 流程定义。
     *
     * @return 定义
     */
    @Bean
    public ProcessDefinition pointsGrantApprovalDefinition() {
        return new ProcessDefinition(CODE, 1,
                List.of(ProcessNode.start("start"),
                        ProcessNode.gateway("byPoints"),
                        ProcessNode.userTask("managerReview", Set.of(), Set.of(MANAGER_ROLE))
                                .withName("经理审批").withClaimLease(Duration.ofHours(2)).withDueIn(Duration.ofHours(24)),
                        ProcessNode.userTask("directorCountersign", Set.of(), Set.of())
                                .withName("总监会签").withMultiInstance(MultiInstance.all("directors", APPROVE, REJECT)),
                        ProcessNode.end(APPROVED),
                        ProcessNode.end("rejected")),
                List.of(new ProcessTransition("start", "START", "byPoints"),
                        new ProcessTransition("byPoints", "large", "directorCountersign", "points > " + LARGE_GRANT_THRESHOLD),
                        new ProcessTransition("byPoints", "normal", "managerReview"),
                        new ProcessTransition("managerReview", APPROVE, APPROVED),
                        new ProcessTransition("managerReview", REJECT, "rejected"),
                        new ProcessTransition("directorCountersign", APPROVE, APPROVED),
                        new ProcessTransition("directorCountersign", REJECT, "rejected")));
    }
}
