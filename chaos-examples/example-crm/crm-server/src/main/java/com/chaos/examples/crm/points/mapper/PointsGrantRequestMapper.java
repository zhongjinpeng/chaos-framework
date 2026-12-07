package com.chaos.examples.crm.points.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.chaos.examples.crm.points.entity.PointsGrantRequestEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 积分发放申请 Mapper，只使用 BaseMapper 的单表增改查。
 *
 * @author Michael
 * @since 1.0.0
 */
@Mapper
public interface PointsGrantRequestMapper extends BaseMapper<PointsGrantRequestEntity> {
}
