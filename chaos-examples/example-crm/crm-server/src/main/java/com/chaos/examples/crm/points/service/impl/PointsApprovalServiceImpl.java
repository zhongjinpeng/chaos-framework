package com.chaos.examples.crm.points.service.impl;

import com.chaos.audit.operation.OperationLog;
import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.number.BusinessNumberGenerator;
import com.chaos.core.result.PageQuery;
import com.chaos.core.result.PageResult;
import com.chaos.examples.crm.points.config.PointsApprovalProcess;
import com.chaos.examples.crm.points.entity.PointsGrantRequestEntity;
import com.chaos.examples.crm.points.mapper.PointsGrantRequestMapper;
import com.chaos.examples.crm.points.model.dto.PointsApprovalDTO;
import com.chaos.examples.crm.points.model.dto.PointsGrantRequestDTO;
import com.chaos.examples.crm.points.model.vo.PointsApprovalTaskVO;
import com.chaos.examples.crm.points.model.vo.PointsGrantRequestVO;
import com.chaos.examples.crm.points.service.PointsApprovalService;
import com.chaos.examples.crm.points.service.PointsApproverService;
import com.chaos.process.ProcessActivity;
import com.chaos.process.ProcessEngine;
import com.chaos.process.ProcessInstance;
import com.chaos.process.ProcessInstanceCommand;
import com.chaos.process.ProcessTask;
import com.chaos.process.ProcessTaskClaimCommand;
import com.chaos.process.ProcessTaskCompletionCommand;
import com.chaos.process.ProcessTaskQuery;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.auth.LoginUserProvider;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 大额积分发放审批：申请落库后发起流程，审批结果由 {@code PointsApprovalListener} 在流程结束时写回。
 *
 * <p>发起与办理都在本地事务中：流程结束事件在同一事务内同步通知监听器，积分流水与申请状态与流程推进一起提交或回滚。</p>
 *
 * <p>职责分离：会签总监由 {@link PointsApproverService} 在服务端确定并排除申请人；领取与办理前校验任务属于该申请，
 * 且办理人不是申请人本人，申请人即使拥有经理角色或审批权限也不能审批自己的申请。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Service
public class PointsApprovalServiceImpl implements PointsApprovalService {

    /**
     * 申请单号规则，对应配置 {@code chaos.number.rules.points-grant}。
     */
    static final String POINTS_GRANT_NUMBER_RULE = "points-grant";

    private final PointsGrantRequestMapper pointsGrantRequestMapper;

    private final ProcessEngine processEngine;

    private final LoginUserProvider loginUserProvider;

    private final BusinessNumberGenerator businessNumberGenerator;

    private final PointsApproverService pointsApproverService;

    public PointsApprovalServiceImpl(PointsGrantRequestMapper pointsGrantRequestMapper, ProcessEngine processEngine,
            LoginUserProvider loginUserProvider, BusinessNumberGenerator businessNumberGenerator,
            PointsApproverService pointsApproverService) {
        this.pointsGrantRequestMapper = pointsGrantRequestMapper;
        this.processEngine = processEngine;
        this.loginUserProvider = loginUserProvider;
        this.businessNumberGenerator = businessNumberGenerator;
        this.pointsApproverService = pointsApproverService;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @OperationLog(module = "points", action = "grant-request",
            description = "申请为客户 #{#dto.customerId()} 发放 #{#dto.points()} 积分，事由：#{#dto.reason()}")
    public PointsGrantRequestVO submit(PointsGrantRequestDTO dto) {
        LoginUser user = currentUser();
        List<String> directors = List.of();
        if (dto.points() > PointsApprovalProcess.LARGE_GRANT_THRESHOLD) {
            directors = pointsApproverService.directors(user.tenantId()).stream()
                    .filter(director -> !director.equals(user.userId()))
                    .toList();
            if (directors.isEmpty()) {
                throw new BizException(CommonErrorCode.CONFLICT, "没有可审批该申请的总监（申请人不能审批自己的申请）");
            }
        }
        PointsGrantRequestEntity request = new PointsGrantRequestEntity();
        request.setTenantId(user.tenantId());
        request.setRequestNo(businessNumberGenerator.next(POINTS_GRANT_NUMBER_RULE, user.tenantId()));
        request.setCustomerId(dto.customerId());
        request.setPoints(dto.points());
        request.setReason(dto.reason());
        request.setRefBizNo(dto.refBizNo());
        request.setStatus("PENDING");
        pointsGrantRequestMapper.insert(request);

        ProcessInstance instance = processEngine.start(new ProcessInstanceCommand(user.tenantId(),
                PointsApprovalProcess.CODE, PointsApprovalProcess.BUSINESS_TYPE, String.valueOf(request.getId()),
                dto.refBizNo(), Map.of("points", dto.points(), "directors", directors),
                "points-grant-" + request.getId(), user.userId()));
        request.setProcessInstanceId(instance.id());
        pointsGrantRequestMapper.updateById(request);
        return new PointsGrantRequestVO(request.getId(), request.getRequestNo(), request.getStatus(), instance.id());
    }

    @Override
    public PageResult<PointsApprovalTaskVO> todo(PageQuery page) {
        LoginUser user = currentUser();
        return processEngine.todoTasks(new ProcessTaskQuery(user.tenantId(), user.userId(), user.roles(), page))
                .map(PointsApprovalServiceImpl::toVO);
    }

    @Override
    public PointsApprovalTaskVO claim(PointsApprovalDTO dto) {
        LoginUser user = currentUser();
        requireApprovableTask(user, dto);
        return toVO(processEngine.claim(new ProcessTaskClaimCommand(user.tenantId(), dto.taskId(), user.userId(),
                user.roles(), dto.version())));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @OperationLog(module = "points", action = "approve", description = "审批积分发放：#{#dto.action()}，意见：#{#dto.comment()}")
    public PointsApprovalTaskVO complete(PointsApprovalDTO dto) {
        LoginUser user = currentUser();
        requireApprovableTask(user, dto);
        // 请求号取任务与版本：同一页面重复提交是幂等重放，刷新后基于新版本的提交是新请求。
        return toVO(processEngine.complete(new ProcessTaskCompletionCommand(user.tenantId(), dto.taskId(),
                dto.action(), user.userId(), dto.comment(), dto.version(), dto.taskId() + ":" + dto.version())));
    }

    @Override
    public List<ProcessActivity> history(Long requestId) {
        LoginUser user = currentUser();
        return processEngine.history(user.tenantId(), requestOf(user, requestId).getProcessInstanceId());
    }

    /**
     * 任务必须是该申请当前流程的活动任务，且办理人不是申请人本人。
     */
    private void requireApprovableTask(LoginUser user, PointsApprovalDTO dto) {
        PointsGrantRequestEntity request = requestOf(user, dto.requestId());
        String instanceId = request.getProcessInstanceId();
        boolean taskOfRequest = processEngine.activeTasks(user.tenantId(), instanceId).stream()
                .anyMatch(task -> task.id().equals(dto.taskId()));
        if (!taskOfRequest) {
            throw new BizException(CommonErrorCode.NOT_FOUND, "审批任务不存在");
        }
        if (user.userId().equals(processEngine.instance(user.tenantId(), instanceId).startedBy())) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "不能审批自己提交的申请");
        }
    }

    private PointsGrantRequestEntity requestOf(LoginUser user, Long requestId) {
        PointsGrantRequestEntity request = requestId == null ? null : pointsGrantRequestMapper.selectById(requestId);
        if (request == null || !user.tenantId().equals(request.getTenantId()) || request.getProcessInstanceId() == null) {
            throw new BizException(CommonErrorCode.NOT_FOUND, "积分发放申请不存在");
        }
        return request;
    }

    private LoginUser currentUser() {
        return loginUserProvider.currentUser()
                .orElseThrow(() -> new BizException(CommonErrorCode.UNAUTHORIZED, "未登录"));
    }

    private static PointsApprovalTaskVO toVO(ProcessTask task) {
        return new PointsApprovalTaskVO(task.id(), task.version(), task.nodeKey(), task.businessId(),
                task.status().name(), task.assigneeId(), task.overdue(), task.createdAt());
    }
}
