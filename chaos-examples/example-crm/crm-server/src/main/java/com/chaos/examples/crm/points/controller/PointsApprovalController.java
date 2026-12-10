package com.chaos.examples.crm.points.controller;

import com.chaos.core.result.PageQuery;
import com.chaos.core.result.PageResult;
import com.chaos.examples.crm.points.model.dto.PointsApprovalDTO;
import com.chaos.examples.crm.points.model.dto.PointsGrantRequestDTO;
import com.chaos.examples.crm.points.model.vo.PointsApprovalTaskVO;
import com.chaos.examples.crm.points.model.vo.PointsGrantRequestVO;
import com.chaos.examples.crm.points.service.PointsApprovalService;
import com.chaos.process.ProcessActivity;
import com.chaos.security.annotation.RequireAccess;
import com.chaos.web.idempotent.Idempotent;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import java.util.List;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 大额积分发放审批接口。
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@RestController
@RequestMapping("/api/crm/points-approvals")
public class PointsApprovalController {

    private final PointsApprovalService pointsApprovalService;

    public PointsApprovalController(PointsApprovalService pointsApprovalService) {
        this.pointsApprovalService = pointsApprovalService;
    }

    /**
     * 提交大额积分发放申请。
     */
    @PostMapping("/submit")
    @Idempotent
    @RequireAccess(action = "crm:points:grant", resourceType = "points", resourceId = "#dto.customerId")
    public PointsGrantRequestVO submit(@Valid @RequestBody PointsGrantRequestDTO dto) {
        return pointsApprovalService.submit(dto);
    }

    /**
     * 我的审批待办。
     */
    @GetMapping("/todo")
    @RequireAccess(action = "crm:points:approve", resourceType = "points")
    public PageResult<PointsApprovalTaskVO> todo(@RequestParam(defaultValue = "1") @Positive long pageNo,
            @RequestParam(defaultValue = "20") @Positive long pageSize) {
        return pointsApprovalService.todo(new PageQuery(pageNo, pageSize));
    }

    /**
     * 领取待办。
     */
    @PostMapping("/claim")
    @RequireAccess(action = "crm:points:approve", resourceType = "points")
    public PointsApprovalTaskVO claim(@Valid @RequestBody PointsApprovalDTO dto) {
        return pointsApprovalService.claim(dto);
    }

    /**
     * 同意或驳回。
     */
    @PostMapping("/complete")
    @RequireAccess(action = "crm:points:approve", resourceType = "points")
    public PointsApprovalTaskVO complete(@Valid @RequestBody PointsApprovalDTO dto) {
        return pointsApprovalService.complete(dto);
    }

    /**
     * 申请的审批记录。
     */
    @GetMapping("/history")
    @RequireAccess(action = "crm:points:read", resourceType = "points")
    public List<ProcessActivity> history(@RequestParam @Positive Long requestId) {
        return pointsApprovalService.history(requestId);
    }
}
