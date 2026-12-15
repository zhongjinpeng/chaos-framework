package com.chaos.process.support;

import com.chaos.core.result.PageQuery;
import com.chaos.core.result.PageResult;
import com.chaos.process.ProcessActivity;
import com.chaos.process.ProcessDefinition;
import com.chaos.process.ProcessErrorCode;
import com.chaos.process.ProcessException;
import com.chaos.process.ProcessInstance;
import com.chaos.process.ProcessStore;
import com.chaos.process.ProcessTask;
import com.chaos.process.ProcessTaskStatus;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * 单进程内存存储，仅用于开发和测试：重启后数据丢失，多实例之间不共享。生产环境会被生产安全检查拒绝。
 *
 * <p>事务通过整体加锁与写前快照实现：{@link #inTransaction(Supplier)} 中抛出异常时恢复到进入前的状态，
 * 与 JDBC 存储的回滚语义一致。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class InMemoryProcessStore implements ProcessStore {

    private State state = new State();

    @Override
    public synchronized <T> T inTransaction(Supplier<T> work) {
        State before = state.copy();
        try {
            return work.get();
        } catch (RuntimeException | Error ex) {
            state = before;
            throw ex;
        }
    }

    @Override
    public synchronized Optional<ProcessDefinition> findDefinition(String tenantId, String code, int version) {
        return Optional.ofNullable(state.definitions.get(new DefinitionKey(tenantId, code, version)));
    }

    @Override
    public synchronized Optional<ProcessDefinition> findLatestDefinition(String tenantId, String code) {
        Comparator<ProcessDefinition> byVersion = Comparator.comparingInt(ProcessDefinition::version);
        return state.definitions.values().stream()
                .filter(definition -> Objects.equals(definition.tenantId(), tenantId) && definition.code().equals(code))
                .max(byVersion)
                .or(() -> state.definitions.values().stream()
                        .filter(definition -> definition.tenantId() == null && definition.code().equals(code))
                        .max(byVersion));
    }

    @Override
    public synchronized void insertDefinition(ProcessDefinition definition) {
        state.definitions.put(new DefinitionKey(definition.tenantId(), definition.code(), definition.version()),
                definition);
    }

    @Override
    public synchronized boolean insertInstance(ProcessInstance instance) {
        boolean conflict = state.instances.values().stream().anyMatch(existing -> !existing.status().ended()
                && existing.tenantId().equals(instance.tenantId())
                && existing.processCode().equals(instance.processCode())
                && existing.businessType().equals(instance.businessType())
                && existing.businessId().equals(instance.businessId()));
        if (conflict) {
            return false;
        }
        state.instances.put(instance.id(), instance);
        return true;
    }

    @Override
    public synchronized boolean updateInstance(ProcessInstance instance, long expectedVersion) {
        ProcessInstance current = state.instances.get(instance.id());
        if (current == null || current.version() != expectedVersion) {
            return false;
        }
        state.instances.put(instance.id(), instance);
        return true;
    }

    @Override
    public synchronized Optional<ProcessInstance> findInstance(String instanceId) {
        return Optional.ofNullable(state.instances.get(instanceId));
    }

    @Override
    public synchronized void insertTask(ProcessTask task) {
        state.tasks.put(task.id(), task);
    }

    @Override
    public synchronized boolean updateTask(ProcessTask task, long expectedVersion) {
        ProcessTask current = state.tasks.get(task.id());
        if (current == null || current.version() != expectedVersion) {
            return false;
        }
        state.tasks.put(task.id(), task);
        return true;
    }

    @Override
    public synchronized Optional<ProcessTask> findTask(String taskId) {
        return Optional.ofNullable(state.tasks.get(taskId));
    }

    @Override
    public synchronized List<ProcessTask> findActiveTasks(String instanceId) {
        return tasks(task -> task.processInstanceId().equals(instanceId) && task.status().active(),
                Comparator.comparing(ProcessTask::createdAt));
    }

    @Override
    public synchronized List<ProcessTask> findGroupTasks(String groupId) {
        return tasks(task -> groupId.equals(task.groupId()), Comparator.comparing(ProcessTask::createdAt));
    }

    @Override
    public synchronized PageResult<ProcessTask> findTodoTasks(String tenantId, String userId, Set<String> roleCodes,
            Instant now, PageQuery page) {
        Predicate<ProcessTask> assigned = task -> task.status() == ProcessTaskStatus.CLAIMED
                && userId.equals(task.assigneeId()) && !task.claimExpired(now);
        Predicate<ProcessTask> claimable = task -> (task.status() == ProcessTaskStatus.READY || task.claimExpired(now))
                && (task.candidateUserIds().contains(userId)
                || roleCodes.stream().anyMatch(task.candidateRoleCodes()::contains));
        return page(tasks(task -> task.tenantId().equals(tenantId) && (assigned.test(task) || claimable.test(task)),
                Comparator.comparing(ProcessTask::createdAt).reversed()), page);
    }

    @Override
    public synchronized PageResult<ProcessTask> findDoneTasks(String tenantId, String userId, PageQuery page) {
        return page(tasks(task -> task.tenantId().equals(tenantId) && task.status() == ProcessTaskStatus.COMPLETED
                        && userId.equals(task.assigneeId()),
                Comparator.comparing(ProcessTask::completedAt).reversed()), page);
    }

    @Override
    public synchronized PageResult<ProcessInstance> findStartedInstances(String tenantId, String userId,
            PageQuery page) {
        List<ProcessInstance> started = state.instances.values().stream()
                .filter(instance -> instance.tenantId().equals(tenantId) && userId.equals(instance.startedBy()))
                .sorted(Comparator.comparing(ProcessInstance::startedAt).reversed())
                .toList();
        return page(started, page);
    }

    @Override
    public synchronized List<ProcessTask> findOverdueCandidates(Instant now, int limit) {
        return tasks(task -> task.status().active() && !task.overdue() && task.dueAt() != null
                && !task.dueAt().isAfter(now), Comparator.comparing(ProcessTask::dueAt)).stream().limit(limit).toList();
    }

    @Override
    public synchronized void insertActivity(ProcessActivity activity) {
        state.activities.add(activity);
    }

    @Override
    public synchronized List<ProcessActivity> findActivities(String instanceId) {
        return state.activities.stream().filter(activity -> activity.processInstanceId().equals(instanceId)).toList();
    }

    @Override
    public synchronized Optional<ProcessRequest> findRequest(String tenantId, String requestId) {
        return Optional.ofNullable(state.requests.get(tenantId + "\u0000" + requestId));
    }

    @Override
    public synchronized void insertRequest(ProcessRequest request) {
        if (state.requests.putIfAbsent(request.tenantId() + "\u0000" + request.requestId(), request) != null) {
            throw new ProcessException(ProcessErrorCode.PROCESS_REQUEST_CONFLICT);
        }
    }

    @Override
    public synchronized int purgeCompletedBefore(Instant before, int limit) {
        Objects.requireNonNull(before, "before must not be null");
        List<String> expiredInstanceIds = state.instances.values().stream()
                .filter(instance -> instance.status().ended()
                        && instance.endedAt() != null
                        && instance.endedAt().isBefore(before))
                .sorted(Comparator.comparing(ProcessInstance::endedAt))
                .limit(Math.max(limit, 1))
                .map(ProcessInstance::id)
                .toList();
        if (expiredInstanceIds.isEmpty()) {
            return 0;
        }
        Set<String> instanceIdSet = new HashSet<>(expiredInstanceIds);
        Set<String> expiredTaskIds = new HashSet<>();
        state.tasks.values().removeIf(task -> {
            if (instanceIdSet.contains(task.processInstanceId())) {
                expiredTaskIds.add(task.id());
                return true;
            }
            return false;
        });
        state.activities.removeIf(activity -> instanceIdSet.contains(activity.processInstanceId()));
        state.requests.values().removeIf(request ->
                ("START".equals(request.type()) && instanceIdSet.contains(request.entityId()))
                        || ("COMPLETE".equals(request.type()) && expiredTaskIds.contains(request.entityId())));
        expiredInstanceIds.forEach(state.instances::remove);
        return expiredInstanceIds.size();
    }

    private List<ProcessTask> tasks(Predicate<ProcessTask> filter, Comparator<ProcessTask> order) {
        return state.tasks.values().stream().filter(filter).sorted(order).toList();
    }

    private static <T> PageResult<T> page(List<T> all, PageQuery page) {
        int from = (int) Math.min(page.offset(), all.size());
        int to = (int) Math.min(from + page.pageSize(), all.size());
        return new PageResult<>(all.subList(from, to), all.size(), page.pageNo(), page.pageSize());
    }

    private record DefinitionKey(String tenantId, String code, int version) {
    }

    /**
     * 全部数据。记录都是不可变的，复制容器即可得到一致快照。
     */
    private static final class State {

        private final Map<DefinitionKey, ProcessDefinition> definitions = new HashMap<>();

        private final Map<String, ProcessInstance> instances = new LinkedHashMap<>();

        private final Map<String, ProcessTask> tasks = new LinkedHashMap<>();

        private final List<ProcessActivity> activities = new ArrayList<>();

        private final Map<String, ProcessRequest> requests = new HashMap<>();

        State copy() {
            State copy = new State();
            copy.definitions.putAll(definitions);
            copy.instances.putAll(instances);
            copy.tasks.putAll(tasks);
            copy.activities.addAll(activities);
            copy.requests.putAll(requests);
            return copy;
        }
    }
}
