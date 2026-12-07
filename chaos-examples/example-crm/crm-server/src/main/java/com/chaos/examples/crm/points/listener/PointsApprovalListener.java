package com.chaos.examples.crm.points.listener;

import com.chaos.examples.crm.points.config.PointsApprovalProcess;
import com.chaos.examples.crm.points.entity.PointsGrantRequestEntity;
import com.chaos.examples.crm.points.mapper.PointsGrantRequestMapper;
import com.chaos.examples.crm.points.model.dto.GrantPointsDTO;
import com.chaos.examples.crm.points.service.PointsService;
import com.chaos.process.ProcessInstance;
import com.chaos.process.event.ProcessCancelledEvent;
import com.chaos.process.event.ProcessCompletedEvent;
import com.chaos.process.event.ProcessTaskOverdueEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 审批结果写回：流程结束时按结束节点发放积分或驳回申请，撤回或取消时关闭申请。
 *
 * <p>在流程操作的同一事务内执行；这里抛出异常会让审批操作回滚，用户重试即可，不会出现“流程已通过、积分没发”。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Component
public class PointsApprovalListener {

    private static final Logger LOGGER = LoggerFactory.getLogger(PointsApprovalListener.class);

    private final PointsGrantRequestMapper pointsGrantRequestMapper;

    private final PointsService pointsService;

    public PointsApprovalListener(PointsGrantRequestMapper pointsGrantRequestMapper, PointsService pointsService) {
        this.pointsGrantRequestMapper = pointsGrantRequestMapper;
        this.pointsService = pointsService;
    }

    /**
     * 审批结束：通过则发放积分。
     *
     * @param event 流程结束事件
     */
    @EventListener
    public void onCompleted(ProcessCompletedEvent event) {
        PointsGrantRequestEntity request = requestOf(event.instance());
        if (request == null) {
            return;
        }
        if (PointsApprovalProcess.APPROVED.equals(event.instance().endNodeKey())) {
            pointsService.grantPoints(new GrantPointsDTO(request.getTenantId(), request.getCustomerId(),
                    request.getPoints(), request.getReason(), request.getRefBizNo()));
            request.setStatus("APPROVED");
        } else {
            request.setStatus("REJECTED");
        }
        pointsGrantRequestMapper.updateById(request);
    }

    /**
     * 申请被撤回或取消。
     *
     * @param event 取消事件
     */
    @EventListener
    public void onCancelled(ProcessCancelledEvent event) {
        PointsGrantRequestEntity request = requestOf(event.instance());
        if (request != null) {
            request.setStatus("CANCELLED");
            pointsGrantRequestMapper.updateById(request);
        }
    }

    /**
     * 审批超时：示例只记录日志，实际业务可发送提醒或转办给上级。
     *
     * @param event 超时事件
     */
    @EventListener
    public void onOverdue(ProcessTaskOverdueEvent event) {
        if (PointsApprovalProcess.CODE.equals(event.instance().processCode())) {
            LOGGER.warn("Points grant approval task {} is overdue, assignee={}", event.task().id(),
                    event.task().assigneeId());
        }
    }

    private PointsGrantRequestEntity requestOf(ProcessInstance instance) {
        if (!PointsApprovalProcess.CODE.equals(instance.processCode())) {
            return null;
        }
        return pointsGrantRequestMapper.selectById(Long.valueOf(instance.businessId()));
    }
}
