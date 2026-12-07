package com.chaos.process;

import com.chaos.core.annotation.Beta;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 已发布流程定义的不可变快照。
 *
 * @param tenantId 租户标识；为空表示所有租户可用的共享定义
 * @param code 流程稳定编码
 * @param version 已发布版本号；运行实例必须固定版本
 * @param nodes 节点列表
 * @param transitions 节点连线列表
 * @author Michael
 * @since 1.0.0
 */
@Beta
public record ProcessDefinition(
        String tenantId,
        String code,
        int version,
        List<ProcessNode> nodes,
        List<ProcessTransition> transitions) {

    /**
     * 创建所有租户共享的流程定义。
     */
    public ProcessDefinition(
            String code,
            int version,
            List<ProcessNode> nodes,
            List<ProcessTransition> transitions) {
        this(null, code, version, nodes, transitions);
    }

    /**
     * 创建流程定义快照并校验基础结构。
     */
    public ProcessDefinition {
        if (tenantId != null && tenantId.isBlank()) {
            throw new IllegalArgumentException("Process tenantId must not be blank; use null for a shared definition");
        }
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("Process code must not be blank");
        }
        if (version <= 0) {
            throw new IllegalArgumentException("Process version must be positive");
        }
        nodes = nodes == null ? List.of() : List.copyOf(nodes);
        transitions = transitions == null ? List.of() : List.copyOf(transitions);
        Map<String, ProcessNode> nodesByKey = new HashMap<>();
        for (ProcessNode node : nodes) {
            if (nodesByKey.putIfAbsent(node.key(), node) != null) {
                throw new IllegalArgumentException("Duplicate process node key: " + node.key());
            }
        }
        List<ProcessNode> startNodes = nodes.stream()
                .filter(node -> node.type() == ProcessNodeType.START)
                .toList();
        if (startNodes.size() != 1) {
            throw new IllegalArgumentException("Process must define exactly one START node");
        }
        if (nodes.stream().filter(node -> node.type() == ProcessNodeType.END).count() == 0) {
            throw new IllegalArgumentException("Process must define at least one END node");
        }
        Set<TransitionKey> transitionKeys = new HashSet<>();
        Map<String, List<String>> targetsBySource = new HashMap<>();
        Map<String, List<String>> sourcesByTarget = new HashMap<>();
        for (ProcessTransition transition : transitions) {
            ProcessNode source = nodesByKey.get(transition.sourceNodeKey());
            if (source == null) {
                throw new IllegalArgumentException(
                        "Process transition source node does not exist: " + transition.sourceNodeKey());
            }
            ProcessNode target = nodesByKey.get(transition.targetNodeKey());
            if (target == null) {
                throw new IllegalArgumentException(
                        "Process transition target node does not exist: " + transition.targetNodeKey());
            }
            TransitionKey transitionKey = new TransitionKey(transition.sourceNodeKey(), transition.event());
            if (!transitionKeys.add(transitionKey)) {
                throw new IllegalArgumentException(
                        "Duplicate process transition: " + transition.sourceNodeKey() + " + " + transition.event());
            }
            if (source.type() == ProcessNodeType.END) {
                throw new IllegalArgumentException("END node must not define outgoing transitions: " + source.key());
            }
            if (target.type() == ProcessNodeType.START) {
                throw new IllegalArgumentException("START node must not define incoming transitions: " + target.key());
            }
            targetsBySource.computeIfAbsent(source.key(), ignored -> new ArrayList<>()).add(target.key());
            sourcesByTarget.computeIfAbsent(target.key(), ignored -> new ArrayList<>()).add(source.key());
        }
        ProcessNode startNode = startNodes.getFirst();
        List<ProcessTransition> startTransitions = transitions.stream()
                .filter(transition -> transition.sourceNodeKey().equals(startNode.key()))
                .toList();
        if (startTransitions.size() != 1 || !"START".equals(startTransitions.getFirst().event())) {
            throw new IllegalArgumentException("START node must define exactly one START transition");
        }
        requireNodeSpecificRules(nodes, transitions);
        requireAllNodesReachable(nodesByKey.keySet(), startNode.key(), targetsBySource);
        requireAllNodesCanReachEnd(nodes, sourcesByTarget);
    }

    /**
     * 按节点类型校验出线：条件只能用在网关出线；网关至多一个默认分支；服务任务只有一条出线；
     * 会签节点的出线只能是通过或驳回事件，且两者都必须存在。
     */
    private static void requireNodeSpecificRules(List<ProcessNode> nodes, List<ProcessTransition> transitions) {
        for (ProcessNode node : nodes) {
            List<ProcessTransition> outgoing = transitions.stream()
                    .filter(transition -> transition.sourceNodeKey().equals(node.key()))
                    .toList();
            boolean gateway = node.type() == ProcessNodeType.EXCLUSIVE_GATEWAY;
            for (ProcessTransition transition : outgoing) {
                if (!gateway && transition.condition() != null) {
                    throw new IllegalArgumentException("Only EXCLUSIVE_GATEWAY transitions can have conditions: "
                            + node.key() + " + " + transition.event());
                }
            }
            if (gateway) {
                if (outgoing.isEmpty()) {
                    throw new IllegalArgumentException("EXCLUSIVE_GATEWAY must have outgoing transitions: " + node.key());
                }
                if (outgoing.stream().filter(transition -> transition.condition() == null).count() > 1) {
                    throw new IllegalArgumentException("EXCLUSIVE_GATEWAY can have at most one default transition: "
                            + node.key());
                }
            }
            if (node.type() == ProcessNodeType.SERVICE_TASK && outgoing.size() != 1) {
                throw new IllegalArgumentException("SERVICE_TASK must have exactly one outgoing transition: " + node.key());
            }
            if (node.type() == ProcessNodeType.USER_TASK && outgoing.isEmpty()) {
                throw new IllegalArgumentException("USER_TASK must have outgoing transitions: " + node.key());
            }
            MultiInstance multiInstance = node.multiInstance();
            if (multiInstance != null) {
                Set<String> events = new HashSet<>();
                outgoing.forEach(transition -> events.add(transition.event()));
                if (!events.equals(Set.of(multiInstance.passEvent(), multiInstance.rejectEvent()))) {
                    throw new IllegalArgumentException("Multi-instance node must have exactly the pass and reject "
                            + "transitions (" + multiInstance.passEvent() + ", " + multiInstance.rejectEvent() + "): "
                            + node.key());
                }
            }
        }
    }

    /**
     * 按标识查找节点。
     *
     * @param nodeKey 节点标识
     * @return 节点
     * @throws IllegalArgumentException 节点不存在
     */
    public ProcessNode node(String nodeKey) {
        return nodes.stream().filter(node -> node.key().equals(nodeKey)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Process node not found: " + nodeKey));
    }

    /**
     * 返回节点的出线（按定义顺序）。
     *
     * @param nodeKey 节点标识
     * @return 出线
     */
    public List<ProcessTransition> outgoing(String nodeKey) {
        return transitions.stream().filter(transition -> transition.sourceNodeKey().equals(nodeKey)).toList();
    }

    private static void requireAllNodesReachable(
            Set<String> nodeKeys,
            String startNodeKey,
            Map<String, List<String>> targetsBySource) {
        Set<String> reachable = traverse(Set.of(startNodeKey), targetsBySource);
        if (!reachable.containsAll(nodeKeys)) {
            Set<String> unreachable = new HashSet<>(nodeKeys);
            unreachable.removeAll(reachable);
            throw new IllegalArgumentException("Process contains unreachable nodes: " + unreachable);
        }
    }

    private static void requireAllNodesCanReachEnd(
            List<ProcessNode> nodes,
            Map<String, List<String>> sourcesByTarget) {
        Set<String> endNodeKeys = nodes.stream()
                .filter(node -> node.type() == ProcessNodeType.END)
                .map(ProcessNode::key)
                .collect(Collectors.toSet());
        Set<String> canReachEnd = traverse(endNodeKeys, sourcesByTarget);
        Set<String> deadEnds = nodes.stream()
                .map(ProcessNode::key)
                .filter(nodeKey -> !canReachEnd.contains(nodeKey))
                .collect(Collectors.toSet());
        if (!deadEnds.isEmpty()) {
            throw new IllegalArgumentException("Process nodes cannot reach an END node: " + deadEnds);
        }
    }

    private static Set<String> traverse(Set<String> initialNodes, Map<String, List<String>> adjacentNodes) {
        Set<String> visited = new HashSet<>(initialNodes);
        ArrayDeque<String> pending = new ArrayDeque<>(initialNodes);
        while (!pending.isEmpty()) {
            String current = pending.removeFirst();
            for (String adjacent : adjacentNodes.getOrDefault(current, List.of())) {
                if (visited.add(adjacent)) {
                    pending.addLast(adjacent);
                }
            }
        }
        return visited;
    }

    private record TransitionKey(String sourceNodeKey, String event) {
    }
}
