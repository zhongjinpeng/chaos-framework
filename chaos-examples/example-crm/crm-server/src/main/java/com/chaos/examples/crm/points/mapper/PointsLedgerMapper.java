package com.chaos.examples.crm.points.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.chaos.examples.crm.points.entity.PointsLedgerEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 客户积分台账 MyBatis-Plus Mapper 接口。
 *
 * @author Michael
 * @since 1.0.0
 */
@Mapper
public interface PointsLedgerMapper extends BaseMapper<PointsLedgerEntity> {

    /**
     * 汇总指定客户的当前可用积分总额。SQL 见 {@code resources/mapper/points/PointsLedgerMapper.xml}。
     *
     * @param customerId 客户主键
     * @return 积分余额
     */
    int sumPointsByCustomerId(@Param("customerId") Long customerId);
}
