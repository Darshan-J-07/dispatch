package io.dispatch.domain;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class Dag {
    private Dag() {}

    public enum Policy {
        REQUIRE_SUCCESS, ALL_TERMINAL;

        public boolean permits(List<JobState> parents) {
            return parents.stream().allMatch(state -> this == REQUIRE_SUCCESS ? state == JobState.SUCCEEDED : state.terminal());
        }
    }

    public record Node(String key, JobSpec job, List<String> dependsOn) {}
    public record Spec(String name, Policy policy, List<Node> nodes) {}

    public static List<String> topologicalOrder(List<Node> nodes) {
        if (nodes == null || nodes.isEmpty() || nodes.size() > 100) invalid("A workflow needs 1–100 nodes");
        Map<String, List<String>> children = new LinkedHashMap<>();
        Map<String, Integer> indegree = new LinkedHashMap<>();
        for (Node node : nodes) {
            if (node == null || node.key == null || !node.key.matches("[A-Za-z0-9_-]{1,64}")) invalid("Invalid node key");
            if (children.putIfAbsent(node.key, new ArrayList<>()) != null) invalid("Duplicate node key");
        }
        int totalEdges = 0;
        for (Node node : nodes) {
            List<String> parents = node.dependsOn == null ? List.of() : node.dependsOn;
            totalEdges += parents.size();
            if (totalEdges > 1000) invalid("A workflow can have up to 1000 edges");
            var seen = new HashSet<String>();
            for (String parent : parents) {
                if (!children.containsKey(parent)) invalid("Dependency references an unknown node");
                if (node.key.equals(parent)) invalid("A node cannot depend on itself");
                if (!seen.add(parent)) invalid("Duplicate dependency");
                children.get(parent).add(node.key);
            }
            indegree.put(node.key, parents.size());
        }
        var ready = new ArrayDeque<String>();
        indegree.forEach((key, degree) -> { if (degree == 0) ready.add(key); });
        var ordered = new ArrayList<String>();
        while (!ready.isEmpty()) {
            String node = ready.removeFirst();
            ordered.add(node);
            for (String child : children.get(node)) {
                if (indegree.compute(child, (key, value) -> value - 1) == 0) ready.add(child);
            }
        }
        if (ordered.size() != nodes.size()) invalid("Workflow contains a dependency cycle");
        return List.copyOf(ordered);
    }

    private static void invalid(String message) { throw new DomainError(400, message); }
}
