package com.docarchitect.core.generator.impl;

import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;
import com.docarchitect.core.util.DependencyCycles;
import com.docarchitect.core.util.PackageUse;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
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
    private static final int MAX_PAIRS = 30;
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
        sb.append("An arrow points to the package that is imported. Red arrows connect packages that use each other. "
            + "Other thick arrows are part of a longer circle.\n\n");
        appendCycles(sb, relationships);

        Map<String, List<Relationship>> modules = new TreeMap<>();
        relationships.forEach(relationship ->
            modules.computeIfAbsent(module(relationship.sourceId()), id -> new ArrayList<>()).add(relationship));
        modules.forEach((module, dependencies) -> {
            // A PHP application often has its JavaScript in the same module
            Map<String, List<Relationship>> languages = dependencies.stream().collect(Collectors.groupingBy(
                dependency -> String.valueOf(dependency.technology()), TreeMap::new, Collectors.toList()));
            languages.forEach((language, own) -> appendModule(sb, module, languages.size() > 1 ? " (" + language + ")" : "", own));
        });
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
        appendPairs(sb, cycles.pairs(), relationships);
    }

    /** Lists the packages that use each other, with the direction that is easier to remove. */
    private static void appendPairs(StringBuilder sb, List<DependencyCycles.Pair> pairs, List<Relationship> relationships) {
        if (pairs.isEmpty()) {
            return;
        }
        Map<Edge, String> descriptions = new HashMap<>();
        relationships.forEach(relationship ->
            descriptions.put(new Edge(relationship.sourceId(), relationship.targetId()), relationship.description()));
        record Row(Edge strong, Edge weak, int strongFiles, int weakFiles) {}
        List<Row> rows = pairs.stream().map(pair -> {
            Edge forward = new Edge(pair.first(), pair.second());
            Edge back = new Edge(pair.second(), pair.first());
            int forwardFiles = PackageUse.files(descriptions.get(forward));
            int backFiles = PackageUse.files(descriptions.get(back));
            return forwardFiles >= backFiles ? new Row(forward, back, forwardFiles, backFiles)
                : new Row(back, forward, backFiles, forwardFiles);
        }).sorted(Comparator.comparingInt(Row::strongFiles).reversed().thenComparing(row -> row.strong().source())
            .thenComparing(row -> row.strong().target())).toList();
        sb.append("### Packages that use each other\n\n")
            .append("Often only a few files cause the circle. They are in the last column.\n\n")
            .append("| Package | Uses | Files | Files back | Where the circle closes |\n")
            .append("|---------|------|-------|------------|-------------------------|\n");
        rows.stream().limit(MAX_PAIRS).forEach(row -> sb.append("| `").append(row.strong().source()).append("` | `")
            .append(row.strong().target()).append("` | ").append(row.strongFiles() == 0 ? "" : row.strongFiles()).append(" | ")
            .append(row.weakFiles() == 0 ? "" : row.weakFiles()).append(" | ")
            .append(PackageUse.examples(descriptions.get(row.weak())).stream().map(file -> "`" + file + "`")
                .collect(Collectors.joining(", "))).append(row.weakFiles() > PackageUse.MAX_EXAMPLES ? ", ..." : "").append(" |\n"));
        if (rows.size() > MAX_PAIRS) {
            sb.append("\nThese are the ").append(MAX_PAIRS).append(" strongest of ").append(rows.size())
                .append(" pairs. `model.json` has all dependencies.\n");
        }
        sb.append('\n');
    }

    private static void appendModule(StringBuilder sb, String module, String language, List<Relationship> dependencies) {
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

        sb.append("## ").append(module.isEmpty() ? "Project" : module).append(language).append("\n\n");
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
        List<Integer> red = new ArrayList<>();
        int arrowCount = 0;
        for (Edge edge : edges) {
            boolean isPair = edges.contains(new Edge(edge.target(), edge.source()));
            if (isPair && edge.source().compareTo(edge.target()) > 0) {
                continue; // One arrow with two heads
            }
            boolean isCircular = groups.stream().anyMatch(group -> group.containsAll(List.of(edge.source(), edge.target())));
            for (String label : List.of(edge.source(), edge.target())) {
                nodes.computeIfAbsent(label, key -> "p" + nodes.size());
            }
            arrows.append("  ").append(nodes.get(edge.source())).append(isPair ? " <==> " : isCircular ? " ==> " : " --> ")
                .append(nodes.get(edge.target())).append('\n');
            if (isPair) {
                red.add(arrowCount);
            }
            arrowCount++;
        }
        sb.append("```mermaid\ngraph LR\n");
        nodes.forEach((label, id) -> {
            boolean isModule = label.startsWith(":");
            String text = (isModule ? label.substring(1) : label).replace("\"", "#quot;");
            sb.append("  ").append(id).append(isModule ? "([\"" : "[\"").append(text)
                .append(isModule ? "\"])" : "\"]").append('\n');
        });
        sb.append(arrows).append(circularStyle(red)).append("```\n\n");
    }

    /** Returns the line that makes the arrows with these numbers red, or an empty text. */
    static String circularStyle(List<Integer> arrows) {
        return arrows.isEmpty() ? "" : "  linkStyle " + arrows.stream().map(String::valueOf).collect(Collectors.joining(","))
            + " stroke:#d62728,stroke-width:3px\n";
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
