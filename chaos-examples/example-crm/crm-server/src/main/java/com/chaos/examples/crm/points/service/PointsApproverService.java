package com.chaos.examples.crm.points.service;

import java.util.List;

/**
 * 积分发放审批人目录：确定大额申请的会签总监。
 *
 * <p>审批人只能由服务端确定，不能由申请人在请求中指定，否则申请人可以把自己或同伙列为审批人。
 * 示例实现读取配置 {@code example.points-approval.directors}；真实业务应对接组织架构。</p>
 *
 * @author Michael
 * @since 3.0.0
 */
public interface PointsApproverService {

    /**
     * 指定租户的会签总监用户 ID。
     *
     * @param tenantId 租户
     * @return 总监用户 ID，可能为空
     */
    List<String> directors(String tenantId);
}
