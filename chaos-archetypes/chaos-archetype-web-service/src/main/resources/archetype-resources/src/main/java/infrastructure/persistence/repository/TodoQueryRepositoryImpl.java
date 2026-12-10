package ${package}.infrastructure.persistence.repository;

import ${package}.application.port.TodoQueryRepository;
import ${package}.application.result.TodoResult;
import ${package}.domain.model.todo.Todo;
import ${package}.infrastructure.persistence.InMemoryTodoStore;
import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Repository;

/**
 * 待办读侧查询的内存实现：按租户过滤，直接投影为 {@link TodoResult}。
 *
 * @author Michael
 * @since 1.0.0
 */
@Repository
public class TodoQueryRepositoryImpl implements TodoQueryRepository {

    private final InMemoryTodoStore inMemoryTodoStore;

    public TodoQueryRepositoryImpl(InMemoryTodoStore inMemoryTodoStore) {
        this.inMemoryTodoStore = inMemoryTodoStore;
    }

    @Override
    public List<TodoResult> listByTenant(String tenantId) {
        return inMemoryTodoStore.all().stream()
                .filter(todo -> todo.tenantId().equals(tenantId))
                .sorted(Comparator.comparing(Todo::title))
                .map(TodoResult::from)
                .toList();
    }
}
