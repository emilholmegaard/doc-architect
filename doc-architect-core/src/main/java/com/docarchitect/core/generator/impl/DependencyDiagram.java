package com.docarchitect.core.generator.impl;

import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.Dependency;
import com.docarchitect.core.model.RelationshipType;
import com.docarchitect.core.util.EntityLookup;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Draws the components, the relationships between them (dotted arrows) and the libraries they use (solid arrows).
 *
 * <p>If there is too much for one diagram, relationships between components go first, followed by the libraries that
 * most components use. A note under the diagram says what is missing.</p>
 */
final class DependencyDiagram {

    /** Mermaid 10 and 11 refuse diagrams with more than 500 edges. */
    private static final int MAX_EDGES = 400;
    /** Libraries only fill a shortened diagram up to this number of edges, so it stays readable. */
    private static final int SHORTENED_EDGES = 150;

    private record Edge(String source, String target) {}

    private record Library(String group, String artifact) {

        /** Has a prefix, because names such as "click" and "end" are Mermaid keywords. */
        String nodeId() {
            return "lib_" + MermaidGenerator.sanitizeId(group + "_" + artifact);
        }
    }

    private DependencyDiagram() {
        // Utility class
    }

    static String create(ArchitectureModel model) {
        List<Edge> relationships = relationships(model);
        Map<Library, Set<String>> libraries = libraries(model.dependencies());
        Set<String> ambiguousNames = ambiguousNames(libraries.keySet());

        String graph = graph(model.components(), relationships, libraries, ambiguousNames);
        String note = "";
        if (relationships.size() + edgeCount(libraries) > MAX_EDGES || isTooLong(graph)) {
            List<Component> components = model.components();
            List<Edge> shown = relationships.subList(0, Math.min(MAX_EDGES, relationships.size()));
            Map<Library, Set<String>> mostUsed = mostUsed(libraries, SHORTENED_EDGES - shown.size());
            graph = graph(components, shown, mostUsed, ambiguousNames);
            if (isTooLong(graph)) {
                mostUsed = Map.of();
                components = connected(components, shown);
                graph = graph(components, shown, mostUsed, ambiguousNames);
            }
            while (isTooLong(graph) && !shown.isEmpty()) {
                shown = shown.subList(0, shown.size() * 3 / 4);
                components = connected(components, shown);
                graph = graph(components, shown, mostUsed, ambiguousNames);
            }
            note = note(List.of(
                missing(mostUsed.size(), libraries.size(), "libraries (the most used ones)"),
                missing(shown.size(), relationships.size(), "relationships between components"),
                missing(components.size(), model.components().size(), "components")));
        }
        return "# Dependency Graph\n\n```mermaid\n" + graph + "```\n" + note;
    }

    private static List<Edge> relationships(ArchitectureModel model) {
        EntityLookup entities = new EntityLookup(model.dataEntities());
        return model.relationships().stream()
            .filter(relationship -> relationship.type() != RelationshipType.IMPORTS)
            .filter(relationship -> !entities.connectsEntities(relationship))
            .map(relationship -> new Edge(relationship.sourceId(), relationship.targetId()))
            .distinct().toList();
    }

    /** Returns the libraries with the ids of the components that use them. */
    private static Map<Library, Set<String>> libraries(List<Dependency> dependencies) {
        Map<Library, Set<String>> libraries = new LinkedHashMap<>();
        dependencies.forEach(dependency -> libraries
            .computeIfAbsent(new Library(dependency.groupId(), dependency.artifactId()), key -> new LinkedHashSet<>())
            .add(dependency.sourceComponentId()));
        return libraries;
    }

    private static Set<String> ambiguousNames(Set<Library> libraries) {
        Set<String> names = new HashSet<>();
        return libraries.stream().map(Library::artifact).filter(name -> !names.add(name)).collect(Collectors.toSet());
    }

    private static Map<Library, Set<String>> mostUsed(Map<Library, Set<String>> libraries, int maxEdges) {
        List<Map.Entry<Library, Set<String>>> sorted = new ArrayList<>(libraries.entrySet());
        sorted.sort(Comparator.comparing((Map.Entry<Library, Set<String>> entry) -> -entry.getValue().size())
            .thenComparing(entry -> entry.getKey().artifact())
            .thenComparing(entry -> entry.getKey().group()));
        Map<Library, Set<String>> shown = new LinkedHashMap<>();
        int edges = 0;
        for (Map.Entry<Library, Set<String>> entry : sorted) {
            edges += entry.getValue().size();
            if (edges > maxEdges) {
                break;
            }
            shown.put(entry.getKey(), entry.getValue());
        }
        return shown;
    }

    private static List<Component> connected(List<Component> components, List<Edge> relationships) {
        Set<String> ids = new HashSet<>();
        relationships.forEach(edge -> ids.addAll(List.of(edge.source(), edge.target())));
        return components.stream().filter(component -> ids.contains(component.id())).toList();
    }

    private static int edgeCount(Map<Library, Set<String>> libraries) {
        return libraries.values().stream().mapToInt(Set::size).sum();
    }

    private static boolean isTooLong(String graph) {
        return graph.length() > MermaidGenerator.MAX_DIAGRAM_LENGTH;
    }

    private static String graph(
        List<Component> components, List<Edge> relationships, Map<Library, Set<String>> libraries, Set<String> ambiguousNames
    ) {
        StringBuilder sb = new StringBuilder("graph LR\n");
        if (components.isEmpty() && relationships.isEmpty() && libraries.isEmpty()) {
            return sb.append("  A[No dependencies found]\n").toString();
        }
        components.forEach(component -> appendNode(sb, MermaidGenerator.sanitizeId(component.id()), component.name()));
        libraries.forEach((library, users) -> {
            appendNode(sb, library.nodeId(), ambiguousNames.contains(library.artifact())
                ? library.group() + "/" + library.artifact() : library.artifact());
            users.forEach(user -> appendEdge(sb, MermaidGenerator.sanitizeId(user), " --> ", library.nodeId()));
        });
        relationships.forEach(edge -> appendEdge(sb, MermaidGenerator.sanitizeId(edge.source()), " -.-> ",
            MermaidGenerator.sanitizeId(edge.target())));
        return sb.toString();
    }

    private static void appendNode(StringBuilder sb, String id, String label) {
        sb.append("  ").append(id).append("[\"").append(MermaidGenerator.escape(label)).append("\"]\n");
    }

    private static void appendEdge(StringBuilder sb, String source, String arrow, String target) {
        sb.append("  ").append(source).append(arrow).append(target).append('\n');
    }

    private static String missing(int shown, int all, String what) {
        return shown < all ? shown + " of " + all + " " + what : "";
    }

    private static String note(List<String> missing) {
        return "\nThe diagram is too large to show everything. It shows "
            + missing.stream().filter(text -> !text.isEmpty()).collect(Collectors.joining(", "))
            + ". The dependency matrix has all libraries, and `model.json` has everything.\n";
    }
}
