package com.chaos.examples.crm.points.service.impl;

import com.chaos.examples.crm.points.service.PointsApproverService;
import java.util.List;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

/**
 * 示例审批人目录：所有租户共用配置项 {@code example.points-approval.directors} 中的总监用户 ID。
 *
 * <p>真实业务应按租户从组织架构查询，替换本实现即可。</p>
 *
 * @author Michael
 * @since 3.0.0
 */
@Service
public class PointsApproverServiceImpl implements PointsApproverService {

    private final List<String> directors;

    public PointsApproverServiceImpl(Environment environment) {
        this.directors = Binder.get(environment)
                .bind("example.points-approval.directors", Bindable.listOf(String.class))
                .orElse(List.of())
                .stream()
                .filter(id -> id != null && !id.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
    }

    @Override
    public List<String> directors(String tenantId) {
        return directors;
    }
}
