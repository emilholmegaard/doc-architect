package com.docarchitect.core.diff;

import com.docarchitect.core.model.Relationship;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Finds circular dependencies between components.
 */
final class DependencyCycles {

    private final Map<String, Set<String>> targets = new TreeMap<>();

    DependencyCycles(Collection<Relationship> relationships) {
        relationships.stream()
            .filter(relationship -> !relationship.sourceId().equals(relationship.targetId()))
            .forEach(relationship -> targets
                .computeIfAbsent(relationship.sourceId(), id -> new TreeSet<>()).add(relationship.targetId()));
    }

    /**
     * Returns the groups of components that all depend on each other, directly or indirectly.
     */
    List<Set<String>> groups() {
        Map<String, Set<String>> reachable = new TreeMap<>();
        targets.keySet().forEach(id -> reachable.put(id, reachableFrom(id)));
        Set<String> grouped = new HashSet<>();
        List<Set<String>> groups = new ArrayList<>();
        reachable.forEach((id, others) -> {
            if (!others.contains(id) || grouped.contains(id)) {
                return;
            }
            Set<String> group = new TreeSet<>(others);
            group.removeIf(other -> !reachable.getOrDefault(other, Set.of()).contains(id));
            grouped.addAll(group);
            groups.add(group);
        });
        return groups;
    }

    /**
     * Returns a shortest path from the first component in a group back to itself.
     */
    List<String> path(Set<String> group) {
        String start = group.iterator().next();
        Deque<List<String>> paths = new ArrayDeque<>(List.of(List.of(start)));
        Set<String> visited = new HashSet<>();
        while (!paths.isEmpty()) {
            List<String> path = paths.remove();
            for (String next : targets.getOrDefault(path.getLast(), Set.of())) {
                if (next.equals(start) || visited.add(next)) {
                    List<String> longer = new ArrayList<>(path);
                    longer.add(next);
                    if (next.equals(start)) {
                        return longer;
                    }
                    paths.add(longer);
                }
            }
        }
        return List.copyOf(group);
    }

    private Set<String> reachableFrom(String start) {
        Set<String> found = new LinkedHashSet<>();
        Deque<String> open = new ArrayDeque<>(targets.get(start));
        while (!open.isEmpty()) {
            String id = open.pop();
            if (found.add(id)) {
                open.addAll(targets.getOrDefault(id, Set.of()));
            }
        }
        return found;
    }
}
