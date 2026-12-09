package com.chaos.process;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ProcessDefinitionTest {

    @Test
    void shouldCreateImmutableProcessDefinitionSnapshot() {
        ProcessDefinition definition = new ProcessDefinition(
                "ENTRUSTMENT_REVIEW",
                1,
                List.of(
                        new ProcessNode("start", ProcessNodeType.START),
                        new ProcessNode("review", ProcessNodeType.USER_TASK),
                        new ProcessNode("end", ProcessNodeType.END)),
                List.of(
                        new ProcessTransition("start", "START", "review"),
                        new ProcessTransition("review", "APPROVE", "end")));

        assertEquals("ENTRUSTMENT_REVIEW", definition.code());
        assertEquals(null, definition.tenantId());
        assertEquals(1, definition.version());
        assertThrows(UnsupportedOperationException.class,
                () -> definition.nodes().add(new ProcessNode("other", ProcessNodeType.END)));
    }

    @Test
    void shouldRequireStartAndEndNodes() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new ProcessDefinition(
                        "INVALID",
                        1,
                        List.of(new ProcessNode("review", ProcessNodeType.USER_TASK)),
                        List.of()));
    }

    @Test
    void shouldRequireExplicitNullForSharedDefinition() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new ProcessDefinition(
                        " ",
                        "SHARED",
                        1,
                        List.of(
                                new ProcessNode("start", ProcessNodeType.START),
                                new ProcessNode("end", ProcessNodeType.END)),
                        List.of(new ProcessTransition("start", "START", "end"))));
    }

    @Test
    void shouldRejectDuplicateNodesAndDanglingTransitions() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new ProcessDefinition(
                        "DUPLICATE_NODE",
                        1,
                        List.of(
                                new ProcessNode("start", ProcessNodeType.START),
                                new ProcessNode("start", ProcessNodeType.END)),
                        List.of()));

        assertThrows(
                IllegalArgumentException.class,
                () -> new ProcessDefinition(
                        "DANGLING_TRANSITION",
                        1,
                        List.of(
                                new ProcessNode("start", ProcessNodeType.START),
                                new ProcessNode("end", ProcessNodeType.END)),
                        List.of(new ProcessTransition("start", "START", "missing"))));
    }

    @Test
    void shouldRejectAmbiguousOrDisconnectedGraphs() {
        List<ProcessNode> nodes = List.of(
                new ProcessNode("start", ProcessNodeType.START),
                new ProcessNode("review", ProcessNodeType.USER_TASK),
                new ProcessNode("end", ProcessNodeType.END));

        assertThrows(
                IllegalArgumentException.class,
                () -> new ProcessDefinition(
                        "AMBIGUOUS",
                        1,
                        nodes,
                        List.of(
                                new ProcessTransition("start", "START", "review"),
                                new ProcessTransition("review", "APPROVE", "end"),
                                new ProcessTransition("review", "APPROVE", "start"))));

        assertThrows(
                IllegalArgumentException.class,
                () -> new ProcessDefinition(
                        "DISCONNECTED",
                        1,
                        nodes,
                        List.of(new ProcessTransition("start", "START", "end"))));
    }

    @Test
    void shouldOnlyAllowTaskAssignmentOnUserTasks() {
        ProcessNode review = ProcessNode.userTask("review", Set.of("user-1"), Set.of("reviewer"))
                .withClaimLease(Duration.ofMinutes(5));

        assertEquals(Set.of("reviewer"), review.candidateRoleCodes());
        assertThrows(IllegalArgumentException.class, () -> new ProcessNode("service", ProcessNodeType.SERVICE_TASK,
                null, Set.of("user-1"), Set.of(), null, null, null, "calc", null));
        assertThrows(IllegalArgumentException.class, () -> ProcessNode.serviceTask("calc", " "));
    }

    @Test
    void shouldValidateGatewayServiceTaskAndCountersignTransitions() {
        List<ProcessNode> gatewayNodes = List.of(ProcessNode.start("start"), ProcessNode.gateway("route"),
                ProcessNode.end("a"), ProcessNode.end("b"));
        assertThrows(IllegalArgumentException.class, () -> new ProcessDefinition("TWO_DEFAULTS", 1, gatewayNodes,
                List.of(new ProcessTransition("start", "START", "route"), new ProcessTransition("route", "x", "a"),
                        new ProcessTransition("route", "y", "b"))));
        assertThrows(IllegalArgumentException.class, () -> new ProcessDefinition("CONDITION_ON_TASK", 1,
                List.of(ProcessNode.start("start"), ProcessNode.userTask("t", Set.of(), Set.of()), ProcessNode.end("e")),
                List.of(new ProcessTransition("start", "START", "t"), new ProcessTransition("t", "ok", "e", "a > 1"))));
        assertThrows(IllegalArgumentException.class, () -> new ProcessTransition("route", "x", "a", "amount >"));
        assertThrows(IllegalArgumentException.class, () -> new ProcessDefinition("COUNTERSIGN", 1,
                List.of(ProcessNode.start("start"),
                        ProcessNode.userTask("t", Set.of(), Set.of())
                                .withMultiInstance(MultiInstance.all("approvers", "approve", "reject")),
                        ProcessNode.end("e")),
                List.of(new ProcessTransition("start", "START", "t"), new ProcessTransition("t", "approve", "e"))));
    }

    @Test
    void writableVariablesShouldOnlyApplyToUserTasksAndBeImmutable() {
        HashSet<String> names = new HashSet<>(Set.of("note"));
        ProcessNode node = ProcessNode.userTask("review", Set.of(), Set.of()).withWritableVariables(names);
        names.add("amount");

        assertEquals(Set.of("note"), node.writableVariables());
        assertThrows(UnsupportedOperationException.class, () -> node.writableVariables().add("amount"));
        assertEquals(null, ProcessNode.userTask("review", Set.of(), Set.of()).writableVariables());
        assertThrows(IllegalArgumentException.class,
                () -> ProcessNode.gateway("route").withWritableVariables(Set.of("amount")));
        assertThrows(IllegalArgumentException.class,
                () -> ProcessNode.userTask("review", Set.of(), Set.of()).withWritableVariables(Set.of(" ")));
    }
}
