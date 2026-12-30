package com.docarchitect.core.generator.impl;

import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;
import com.docarchitect.core.util.DependencyCycles;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Draws the dependencies between packages, with one diagram for each module.
 *
 * <p>Other modules are single nodes. Packages of large modules are combined until the diagram is readable. Thick
 * arrows are part of a circular dependency.</p>
 */
final class PackageDiagram {

    private static final int MAX_EDGES = 80;
    /** Mermaid refuses diagrams with more than 500 edges. */
    private static final int MOST_EDGES = 400;
    private static final int FEW_EDGES = 10;
    /** In other languages packages are directories, and those can have a dot in their name. */
    private static final Set<String> DOTTED_NAMES = Set.of("Java", "C#");

    private record Edge(String source, String target) {}

    private PackageDiagram() {
        // Utility class
    }

    static String create(ArchitectureModel model) {
        List<Relationship> relationships = model.relationships().stream()
            .filter(relationship -> relationship.type() == RelationshipType.IMPORTS).toList();
        StringBuilder sb = new StringBuilder("# Package Dependencies\n\n");
        if (relationships.isEmpty()) {
            return sb.append("No package dependencies found.\n").toString();
        }
        sb.append("An arrow points to the package that is imported. Thick arrows are part of a circular dependency.\n\n");
        appendCycles(sb, relationships);

        Map<String, List<Relationship>> modules = new TreeMap<>();
        relationships.forEach(relationship ->
            modules.computeIfAbsent(module(relationship.sourceId()), id -> new ArrayList<>()).add(relationship));
        modules.forEach((module, dependencies) -> appendModule(sb, module, dependencies));
        return sb.toString();
    }

    private static void appendCycles(StringBuilder sb, List<Relationship> relationships) {
        DependencyCycles cycles = new DependencyCycles(relationships);
        List<Set<String>> groups = cycles.groups();
        if (groups.isEmpty()) {
            return;
        }
        sb.append("## Circular dependencies\n\n");
        for (Set<String> group : groups) {
            sb.append("- `").append(String.join("` → `", cycles.path(group))).append('`');
            if (group.size() > 2) {
                sb.append(" (").append(group.size()).append(" packages depend on each other)");
            }
            sb.append('\n');
        }
        sb.append('\n');
    }

    private static void appendModule(StringBuilder sb, String module, List<Relationship> dependencies) {
        String separator = DOTTED_NAMES.contains(dependencies.getFirst().technology()) ? "." : "/";
        Set<String> packages = new TreeSet<>();
        dependencies.forEach(dependency -> List.of(dependency.sourceId(), dependency.targetId()).forEach(id -> {
            if (module(id).equals(module)) {
                packages.add(packageName(id));
            }
        }));
        int prefix = commonSegments(packages, separator);
        int allLevels = packages.stream().mapToInt(name -> split(name, separator).length).max().orElse(1) - prefix;
        int levels = allLevels;
        Set<Edge> edges = edges(module, dependencies, separator, prefix, levels);
        while (edges.size() > MAX_EDGES && levels > 1) {
            Set<Edge> combined = edges(module, dependencies, separator, prefix, levels - 1);
            if (combined.size() < FEW_EDGES && edges.size() <= MOST_EDGES) {
                break; // A crowded diagram says more than one without content
            }
            levels--;
            edges = combined;
        }

        sb.append("## ").append(module.isEmpty() ? "Project" : module).append("\n\n");
        if (levels < allLevels) {
            sb.append("Packages are combined, because this module has ").append(dependencies.size())
                .append(" dependencies. A circle between combined packages isn't always one between "
                    + "the packages inside them. `model.json` has all dependencies.\n\n");
        }
        appendGraph(sb, edges);
    }

    private static Set<Edge> edges(
        String module, List<Relationship> dependencies, String separator, int prefix, int levels
    ) {
        return dependencies.stream()
            .map(dependency -> new Edge(
                label(module, dependency.sourceId(), separator, prefix, levels),
                label(module, dependency.targetId(), separator, prefix, levels)))
            .filter(edge -> !edge.source().equals(edge.target()))
            .collect(Collectors.toCollection(() -> new TreeSet<>(
                Comparator.comparing(Edge::source).thenComparing(Edge::target))));
    }

    private static void appendGraph(StringBuilder sb, Set<Edge> edges) {
        DependencyCycles cycles = new DependencyCycles(edges.stream()
            .map(edge -> new Relationship(edge.source(), edge.target(), RelationshipType.IMPORTS, null, null)).toList());
        List<Set<String>> groups = cycles.groups();
        Map<String, String> nodes = new LinkedHashMap<>();
        StringBuilder arrows = new StringBuilder();
        for (Edge edge : edges) {
            boolean isCircular = groups.stream().anyMatch(group -> group.containsAll(List.of(edge.source(), edge.target())));
            for (String label : List.of(edge.source(), edge.target())) {
                nodes.computeIfAbsent(label, key -> "p" + nodes.size());
            }
            arrows.append("  ").append(nodes.get(edge.source())).append(isCircular ? " ==> " : " --> ")
                .append(nodes.get(edge.target())).append('\n');
        }
        sb.append("```mermaid\ngraph LR\n");
        nodes.forEach((label, id) -> {
            boolean isModule = label.startsWith(":");
            String text = (isModule ? label.substring(1) : label).replace("\"", "#quot;");
            sb.append("  ").append(id).append(isModule ? "([\"" : "[\"").append(text)
                .append(isModule ? "\"])" : "\"]").append('\n');
        });
        sb.append(arrows).append("```\n\n");
    }

    /** Returns the shortened name of a package, or the name of another module with a colon in front. */
    private static String label(String module, String id, String separator, int prefix, int levels) {
        if (!module(id).equals(module)) {
            return ":" + (module(id).isEmpty() ? "Project" : module(id));
        }
        return Arrays.stream(split(packageName(id), separator)).skip(prefix).limit(levels).collect(Collectors.joining(separator));
    }

    /** Counts the leading segments that all packages share. The last one stays, so every package has a name. */
    private static int commonSegments(Set<String> packages, String separator) {
        List<String[]> names = packages.stream().map(name -> split(name, separator)).toList();
        int shortest = names.stream().mapToInt(segments -> segments.length).min().orElse(1);
        int common = 0;
        while (common < shortest) {
            int index = common;
            if (names.stream().map(segments -> segments[index]).distinct().count() > 1) {
                break;
            }
            common++;
        }
        return common < shortest ? common : Math.max(0, shortest - 1);
    }

    private static String[] split(String name, String separator) {
        return name.split(Pattern.quote(separator));
    }

    private static String module(String id) {
        return id.substring(0, Math.max(0, id.lastIndexOf(':')));
    }

    private static String packageName(String id) {
        return id.substring(id.lastIndexOf(':') + 1);
    }
}
