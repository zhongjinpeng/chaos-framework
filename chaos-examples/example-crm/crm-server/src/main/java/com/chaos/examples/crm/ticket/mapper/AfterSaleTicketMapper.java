package com.chaos.examples.crm.ticket.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.chaos.examples.crm.ticket.entity.AfterSaleTicketEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 售后工单 MyBatis-Plus Mapper 接口。
 *
 * @author Michael
 * @since 1.0.0
 */
@Mapper
public interface AfterSaleTicketMapper extends BaseMapper<AfterSaleTicketEntity> {

    /**
     * 统计指定工单号在当前数据库中的记录数。SQL 见 {@code resources/mapper/ticket/AfterSaleTicketMapper.xml}。
     *
     * @param ticketNo 工单编号
     * @return 记录条数
     */
    int countByTicketNo(@Param("ticketNo") String ticketNo);
}
