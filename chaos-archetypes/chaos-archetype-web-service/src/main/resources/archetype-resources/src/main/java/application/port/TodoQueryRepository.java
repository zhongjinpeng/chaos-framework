package ${package}.application.port;

import ${package}.application.result.TodoResult;
import java.util.List;

/**
 * 待办读侧查询端口。
 *
 * <p>列表、详情等读视图直接投影为 {@link TodoResult}，不重建聚合；写操作走领域层 {@code TodoRepository}。
 * 接口属于应用层，实现放在 {@code infrastructure.persistence.repository}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface TodoQueryRepository {

    /**
     * 查询租户下全部待办，按标题排序。
     *
     * @param tenantId 租户 ID
     * @return 待办读模型列表
     */
    List<TodoResult> listByTenant(String tenantId);
}
