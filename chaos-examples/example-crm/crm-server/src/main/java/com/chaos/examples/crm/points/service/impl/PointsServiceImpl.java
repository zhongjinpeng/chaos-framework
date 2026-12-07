package com.chaos.examples.crm.points.service.impl;

import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.examples.crm.points.entity.PointsLedgerEntity;
import com.chaos.examples.crm.points.mapper.PointsLedgerMapper;
import com.chaos.examples.crm.points.model.dto.GrantPointsDTO;
import com.chaos.examples.crm.points.model.vo.PointsBalanceVO;
import com.chaos.examples.crm.points.service.PointsService;
import java.time.LocalDateTime;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 客户积分业务服务实现（传统四层 LAYERED 架构 ServiceImpl 层）。
 *
 * <p>默认使用 {@code Propagation.REQUIRED} 传播行为：当 {@code crm-ticket} 在本地事务中同步调用本服务时自动共享同一事务；
 * 当 {@code CustomerRegistrationPointsListener} 在 {@code REQUIRES_NEW} 新事务中调用本服务时则自动加入该独立新事务。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Service
public class PointsServiceImpl implements PointsService {

    private static final int MAX_SINGLE_GRANT_POINTS = 10_000;

    private final PointsLedgerMapper pointsLedgerMapper;

    public PointsServiceImpl(PointsLedgerMapper pointsLedgerMapper) {
        this.pointsLedgerMapper = pointsLedgerMapper;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PointsBalanceVO grantPoints(GrantPointsDTO dto) {
        if (dto.points() <= 0 || dto.points() > MAX_SINGLE_GRANT_POINTS) {
            throw new BizException(
                    CommonErrorCode.BAD_REQUEST,
                    "单笔发放积分必须在 1.." + MAX_SINGLE_GRANT_POINTS + " 之间，当前值: " + dto.points());
        }
        // 不允许兜底默认租户：静默写入 "default" 会把积分记到错误租户，且难以察觉
        if (dto.tenantId() == null || dto.tenantId().isBlank()) {
            throw new BizException(CommonErrorCode.BAD_REQUEST, "发放积分必须指定租户");
        }
        LocalDateTime now = LocalDateTime.now();
        PointsLedgerEntity entity = new PointsLedgerEntity();
        entity.setTenantId(dto.tenantId());
        entity.setCustomerId(dto.customerId());
        entity.setDeltaPoints(dto.points());
        entity.setReason(dto.reason());
        entity.setRefBizNo(dto.refBizNo());
        entity.setCreatedBy("system");
        entity.setCreatedAt(now);
        entity.setUpdatedBy("system");
        entity.setUpdatedAt(now);
        entity.setDeleted(0);
        pointsLedgerMapper.insert(entity);

        int total = pointsLedgerMapper.sumPointsByCustomerId(dto.customerId());
        return new PointsBalanceVO(dto.customerId(), total, dto.points(), dto.refBizNo());
    }

    @Override
    @Transactional(readOnly = true)
    public int getTotalPoints(Long customerId) {
        return pointsLedgerMapper.sumPointsByCustomerId(customerId);
    }
}
