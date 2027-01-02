package com.docarchitect.core.util;

import com.docarchitect.core.model.Relationship;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Finds circular dependencies between components or packages.
 */
public final class DependencyCycles {

    /**
     * Two components or packages that use each other.
     *
     * @param first ID that comes first in alphabetical order
     * @param second the other ID
     */
    public record Pair(String first, String second) {}

    private final Map<String, Set<String>> targets = new TreeMap<>();

    /**
     * Creates the graph to search.
     *
     * @param relationships dependencies from a source to a target
     */
    public DependencyCycles(Collection<Relationship> relationships) {
        relationships.stream()
            .filter(relationship -> !relationship.sourceId().equals(relationship.targetId()))
            .forEach(relationship -> targets
                .computeIfAbsent(relationship.sourceId(), id -> new TreeSet<>()).add(relationship.targetId()));
    }

    /**
     * Returns the groups of components that all depend on each other, directly or indirectly.
     *
     * @return groups of at least two IDs, sorted
     */
    public List<Set<String>> groups() {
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
     * Returns the pairs that use each other directly. These are the circles that are easiest to understand and to remove,
     * also if they are part of a large group.
     *
     * @return pairs with the IDs in alphabetical order, sorted
     */
    public List<Pair> pairs() {
        List<Pair> pairs = new ArrayList<>();
        targets.forEach((id, others) -> others.stream()
            .filter(other -> id.compareTo(other) < 0 && targets.getOrDefault(other, Set.of()).contains(id))
            .forEach(other -> pairs.add(new Pair(id, other))));
        return pairs;
    }

    /**
     * Returns a shortest path from the first component in a group back to itself.
     *
     * @param group one of the {@link #groups()}
     * @return path that starts and ends with the same ID
     */
    public List<String> path(Set<String> group) {
        return pathBack(List.of(group.iterator().next())).orElseGet(() -> List.copyOf(group));
    }

    /**
     * Returns a shortest circular path that contains a dependency.
     *
     * @param relationship dependency from a source to a target
     * @return path that starts and ends with the source, or empty if the dependency isn't circular
     */
    public Optional<List<String>> pathThrough(Relationship relationship) {
        return relationship.sourceId().equals(relationship.targetId())
            ? Optional.empty() : pathBack(List.of(relationship.sourceId(), relationship.targetId()));
    }

    private Optional<List<String>> pathBack(List<String> firstSteps) {
        String start = firstSteps.getFirst();
        Deque<List<String>> paths = new ArrayDeque<>(List.of(firstSteps));
        Set<String> visited = new HashSet<>();
        while (!paths.isEmpty()) {
            List<String> path = paths.remove();
            for (String next : targets.getOrDefault(path.getLast(), Set.of())) {
                if (next.equals(start) || visited.add(next)) {
                    List<String> longer = new ArrayList<>(path);
                    longer.add(next);
                    if (next.equals(start)) {
                        return Optional.of(longer);
                    }
                    paths.add(longer);
                }
            }
        }
        return Optional.empty();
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
