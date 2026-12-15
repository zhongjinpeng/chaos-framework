package com.chaos.examples.crm.points.service;

import com.chaos.core.result.PageQuery;
import com.chaos.core.result.PageResult;
import com.chaos.examples.crm.points.model.dto.PointsApprovalDTO;
import com.chaos.examples.crm.points.model.dto.PointsGrantRequestDTO;
import com.chaos.examples.crm.points.model.vo.PointsApprovalTaskVO;
import com.chaos.examples.crm.points.model.vo.PointsGrantRequestVO;
import com.chaos.process.ProcessActivity;
import java.util.List;

/**
 * 大额积分发放审批。
 *
 * @author Michael
 * @since 1.0.0
 */
public interface PointsApprovalService {

    /**
     * 提交发放申请并发起审批。
     *
     * @param dto 申请
     * @return 申请
     */
    PointsGrantRequestVO submit(PointsGrantRequestDTO dto);

    /**
     * 当前用户的审批待办。
     *
     * @param page 分页
     * @return 待办
     */
    PageResult<PointsApprovalTaskVO> todo(PageQuery page);

    /**
     * 领取待办。
     *
     * @param dto 任务与版本
     * @return 领取后的任务
     */
    PointsApprovalTaskVO claim(PointsApprovalDTO dto);

    /**
     * 办理（同意或驳回）。
     *
     * @param dto 任务、版本与操作
     * @return 办理后的任务
     */
    PointsApprovalTaskVO complete(PointsApprovalDTO dto);

    /**
     * 申请的审批记录。
     *
     * @param requestId 申请 ID
     * @return 流转历史
     */
    List<ProcessActivity> history(Long requestId);
}
