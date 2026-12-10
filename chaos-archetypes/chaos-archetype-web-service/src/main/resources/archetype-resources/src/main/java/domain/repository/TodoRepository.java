package ${package}.domain.repository;

import ${package}.domain.model.todo.Todo;
import com.chaos.domain.repository.Repository;

/**
 * 待办聚合写仓储接口。
 *
 * <p>只按聚合整体读写（{@code findById}/{@code save}），不承载列表和读视图，读侧查询走应用层
 * {@code TodoQueryRepository}。接口属于领域层，实现放在 infrastructure 层；替换为数据库实现时领域与应用层代码无需改动。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface TodoRepository extends Repository<Todo, String> {
}
