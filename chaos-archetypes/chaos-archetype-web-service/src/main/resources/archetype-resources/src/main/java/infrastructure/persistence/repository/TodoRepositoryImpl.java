package ${package}.infrastructure.persistence.repository;

import ${package}.domain.model.todo.Todo;
import ${package}.domain.repository.TodoRepository;
import ${package}.infrastructure.persistence.InMemoryTodoStore;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/**
 * 待办聚合写仓储的内存实现。
 *
 * @author Michael
 * @since 1.0.0
 */
@Repository
public class TodoRepositoryImpl implements TodoRepository {

    private final InMemoryTodoStore inMemoryTodoStore;

    public TodoRepositoryImpl(InMemoryTodoStore inMemoryTodoStore) {
        this.inMemoryTodoStore = inMemoryTodoStore;
    }

    @Override
    public Optional<Todo> findById(String id) {
        return inMemoryTodoStore.get(id);
    }

    @Override
    public void save(Todo todo) {
        inMemoryTodoStore.put(todo);
    }
}
