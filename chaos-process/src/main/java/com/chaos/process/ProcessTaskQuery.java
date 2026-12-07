package com.chaos.process;

import com.chaos.core.annotation.Beta;
import com.chaos.core.result.PageQuery;
import java.util.Set;

/**
 * 待办查询：指派给用户的任务，以及用户（或其角色）可领取的任务。
 *
 * <p>没有配置候选人的单人任务不会出现在任何人的待办中（任何人都能领取，但不推送给具体的人），
 * 这类任务通过 {@link ProcessEngine#activeTasks(String, String)} 按实例查询。</p>
 *
 * @param tenantId 租户
 * @param userId 用户
 * @param roleCodes 用户的角色
 * @param page 分页
 * @author Michael
 * @since 1.0.0
 */
@Beta
public record ProcessTaskQuery(String tenantId, String userId, Set<String> roleCodes, PageQuery page) {

    /**
     * 复制角色集合。
     */
    public ProcessTaskQuery {
        roleCodes = roleCodes == null ? Set.of() : Set.copyOf(roleCodes);
        page = page == null ? new PageQuery(1, 20) : page;
    }
}
