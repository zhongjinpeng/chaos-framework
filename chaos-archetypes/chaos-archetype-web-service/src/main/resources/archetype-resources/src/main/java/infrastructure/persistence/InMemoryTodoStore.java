package ${package}.infrastructure.persistence;

import ${package}.domain.model.todo.Todo;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * 内存版待办存储，由写仓储和读仓储共用，让生成的项目无需数据库即可启动。
 *
 * <p>接入数据库时：追加 chaos-mybatis-starter，在 {@code infrastructure.persistence.{po,mapper,converter,repository}}
 * 下实现持久化映射，替换本类与两个仓储实现（chaos-mybatis 会自动为 SQL 追加租户条件）。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Component
public class InMemoryTodoStore {

    private final Map<String, Todo> todos = new ConcurrentHashMap<>();

    public void put(Todo todo) {
        todos.put(todo.id(), todo);
    }

    public Optional<Todo> get(String id) {
        return Optional.ofNullable(todos.get(id));
    }

    public Collection<Todo> all() {
        return todos.values();
    }
}
