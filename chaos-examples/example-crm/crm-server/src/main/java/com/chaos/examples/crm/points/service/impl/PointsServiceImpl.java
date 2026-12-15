package com.chaos.examples.crm.points.service.impl;

import com.chaos.core.context.RequestContext;
import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.examples.crm.points.entity.PointsLedgerEntity;
import com.chaos.examples.crm.points.mapper.PointsLedgerMapper;
import com.chaos.examples.crm.points.model.dto.GrantPointsDTO;
import com.chaos.examples.crm.points.model.vo.PointsBalanceVO;
import com.chaos.examples.crm.points.service.PointsService;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.auth.LoginUserProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 客户积分业务服务实现（传统四层 LAYERED 架构 ServiceImpl 层）。
 *
 * <p>默认使用 {@code Propagation.REQUIRED} 传播行为：当 {@code crm-ticket} 在本地事务中同步调用本服务时自动共享同一事务；
 * 当 {@code CustomerRegistrationPointsListener} 在 {@code REQUIRES_NEW} 新事务中调用本服务时则自动加入该独立新事务。</p>
 *
 * <p>积分流水的租户取自当前上下文（请求或 MQ 消息还原的 {@link RequestContext}，缺省时取登录用户），
 * 不接受调用方传入；创建人、更新时间等审计字段由 chaos-mybatis 审计填充写入。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Service
public class PointsServiceImpl implements PointsService {

    private static final int MAX_SINGLE_GRANT_POINTS = 10_000;

    private final PointsLedgerMapper pointsLedgerMapper;

    private final LoginUserProvider loginUserProvider;

    public PointsServiceImpl(PointsLedgerMapper pointsLedgerMapper, LoginUserProvider loginUserProvider) {
        this.pointsLedgerMapper = pointsLedgerMapper;
        this.loginUserProvider = loginUserProvider;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PointsBalanceVO grantPoints(GrantPointsDTO dto) {
        if (dto.points() <= 0 || dto.points() > MAX_SINGLE_GRANT_POINTS) {
            throw new BizException(
                    CommonErrorCode.BAD_REQUEST,
                    "单笔发放积分必须在 1.." + MAX_SINGLE_GRANT_POINTS + " 之间，当前值: " + dto.points());
        }
        PointsLedgerEntity entity = new PointsLedgerEntity();
        entity.setTenantId(currentTenantId());
        entity.setCustomerId(dto.customerId());
        entity.setDeltaPoints(dto.points());
        entity.setReason(dto.reason());
        entity.setRefBizNo(dto.refBizNo());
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

    /**
     * 当前租户：优先取请求上下文（MQ 消费时由消息头还原），其次取登录用户；都没有时拒绝，不兜底默认租户。
     */
    private String currentTenantId() {
        String tenantId = RequestContext.tenantId();
        if (tenantId.isBlank()) {
            tenantId = loginUserProvider.currentUser().map(LoginUser::tenantId).orElse("");
        }
        if (tenantId == null || tenantId.isBlank()) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "当前上下文没有租户，无法发放积分");
        }
        return tenantId;
    }
}
