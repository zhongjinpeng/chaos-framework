package com.chaos.examples.crm.points.model.vo;

/**
 * 客户积分余额视图对象（VO）。
 *
 * @param customerId 客户主键
 * @param totalPoints 最新总积分
 * @param lastGrantedPoints 本次入账积分
 * @param lastRefBizNo 本次关联业务单号
 * @author Michael
 * @since 1.0.0
 */
public record PointsBalanceVO(
        Long customerId,
        int totalPoints,
        int lastGrantedPoints,
        String lastRefBizNo
) {
}
