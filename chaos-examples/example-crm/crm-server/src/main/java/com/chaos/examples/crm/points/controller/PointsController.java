package com.chaos.examples.crm.points.controller;

import com.chaos.examples.crm.points.model.dto.GrantPointsDTO;
import com.chaos.examples.crm.points.model.vo.PointsBalanceVO;
import com.chaos.examples.crm.points.service.PointsService;
import com.chaos.security.annotation.RequireAccess;
import com.chaos.web.idempotent.Idempotent;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 客户积分 REST 控制器（LAYERED 架构 Controller 层）。
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@RestController
@RequestMapping("/api/crm/points")
public class PointsController {

    private final PointsService pointsService;

    public PointsController(PointsService pointsService) {
        this.pointsService = pointsService;
    }

    /**
     * 查询客户当前积分余额。
     */
    @GetMapping("/balance")
    @RequireAccess(action = "crm:points:read", resourceType = "points", resourceId = "#customerId")
    public PointsBalanceVO getBalance(@RequestParam @Positive Long customerId) {
        int total = pointsService.getTotalPoints(customerId);
        return new PointsBalanceVO(customerId, total, 0, "");
    }

    /**
     * 手工发放客户积分。
     */
    @PostMapping("/grant")
    @Idempotent
    @RequireAccess(action = "crm:points:grant", resourceType = "points", resourceId = "#dto.customerId")
    public PointsBalanceVO grant(@Valid @RequestBody GrantPointsDTO dto) {
        return pointsService.grantPoints(dto);
    }
}
