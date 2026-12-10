package ${package}.application.service;

import ${package}.application.command.CreateTodoCommand;
import ${package}.application.port.TodoQueryRepository;
import ${package}.application.result.TodoResult;
import ${package}.domain.model.todo.Todo;
import ${package}.domain.repository.TodoRepository;
import com.chaos.core.context.RequestContext;
import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.security.annotation.Permission;
import com.chaos.service.event.DomainEventPublisher;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * 待办应用服务：编排用例、声明权限、发布领域事件。
 *
 * <p>写操作通过领域层 {@link TodoRepository} 按聚合整体加载和保存；列表等读视图走应用层读端口
 * {@link TodoQueryRepository}，直接返回 {@link TodoResult}，不重建聚合。</p>
 *
 * <p>租户 ID 从 {@link RequestContext} 读取，由 chaos-security 在认证通过后根据登录用户写入，
 * 不接受客户端请求头传入，避免越权访问其他租户数据。</p>
 *
 * <p>接入数据库后，在写操作上加 {@code @Transactional}（或使用 chaos-service 的 {@code TransactionExecutor}），
 * {@link DomainEventPublisher} 会自动在事务提交后再发布事件。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Service
public class TodoApplicationService {

    private final TodoRepository todoRepository;

    private final TodoQueryRepository todoQueryRepository;

    private final DomainEventPublisher domainEventPublisher;

    public TodoApplicationService(
            TodoRepository todoRepository,
            TodoQueryRepository todoQueryRepository,
            DomainEventPublisher domainEventPublisher) {
        this.todoRepository = todoRepository;
        this.todoQueryRepository = todoQueryRepository;
        this.domainEventPublisher = domainEventPublisher;
    }

    /**
     * 查询当前租户的待办。
     */
    @Permission("todo:read")
    public List<TodoResult> list() {
        return todoQueryRepository.listByTenant(currentTenant());
    }

    /**
     * 创建待办。
     */
    @Permission("todo:write")
    public TodoResult create(CreateTodoCommand command) {
        Todo todo = Todo.create(currentTenant(), command.title());
        todoRepository.save(todo);
        domainEventPublisher.publishAll(todo.pullDomainEvents());
        return TodoResult.from(todo);
    }

    /**
     * 完成待办。其他租户的待办按不存在处理，不暴露其存在性。
     */
    @Permission("todo:write")
    public TodoResult complete(String id) {
        String tenantId = currentTenant();
        Todo todo = todoRepository.findById(id)
                .filter(found -> found.tenantId().equals(tenantId))
                .orElseThrow(() -> new BizException(CommonErrorCode.NOT_FOUND, "待办不存在"));
        todo.complete();
        todoRepository.save(todo);
        return TodoResult.from(todo);
    }

    private static String currentTenant() {
        String tenantId = RequestContext.tenantId();
        if (tenantId.isBlank()) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "当前登录用户未绑定租户");
        }
        return tenantId;
    }
}
