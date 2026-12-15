package com.chaos.examples.crm.points.service;

import com.chaos.examples.crm.points.model.dto.GrantPointsDTO;
import com.chaos.examples.crm.points.model.vo.PointsBalanceVO;

/**
 * 客户积分业务服务接口（LAYERED 架构下同时作为同服务兄弟子模块公开协作接口）。
 *
 * <p>当兄弟子模块（如 {@code crm-ticket}）在本地 {@code @Transactional} 中调用 {@link #grantPoints(GrantPointsDTO)} 时，
 * 默认通过 {@code Propagation.REQUIRED} 加入调用方的同一个本地数据库事务，任一环节抛错整体原子回滚。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface PointsService {

    /**
     * 为客户发放积分并返回最新积分余额。
     *
     * @param dto 发放积分入参 DTO
     * @return 客户积分余额 VO
     */
    PointsBalanceVO grantPoints(GrantPointsDTO dto);

    /**
     * 查询指定客户当前积分总额。
     *
     * @param customerId 客户主键
     * @return 积分总额
     */
    int getTotalPoints(Long customerId);
}
