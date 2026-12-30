package com.docarchitect.core.renderer;

import com.docarchitect.core.generator.DiagramType;
import com.docarchitect.core.generator.GeneratedDiagram;

import java.util.Locale;
import java.util.Map;

/**
 * Decides where each generated document is placed in the output directory.
 *
 * <p>Two generators can document the same aspect, for example a dependency graph and a dependency
 * table, so the path depends on both the generator and the diagram type.
 */
public enum OutputLayout {
    /** Documents grouped in directories by topic. */
    HIERARCHICAL,

    /** All documents in one directory. */
    FLAT;

    private static final Map<String, String> KNOWN_PATHS = Map.ofEntries(
        Map.entry(key("mermaid", DiagramType.C4_CONTEXT), "overview/system-context"),
        Map.entry(key("mermaid", DiagramType.C4_CONTAINER), "overview/container-diagram"),
        Map.entry(key("mermaid", DiagramType.C4_COMPONENT), "components/component-diagram"),
        Map.entry(key("mermaid", DiagramType.DEPENDENCY_GRAPH), "dependencies/dependency-graph"),
        Map.entry(key("mermaid", DiagramType.PACKAGE_DEPENDENCIES), "dependencies/package-dependencies"),
        Map.entry(key("mermaid", DiagramType.ER_DIAGRAM), "data/er-diagram"),
        Map.entry(key("mermaid", DiagramType.MESSAGE_FLOW), "messaging/message-flow"),
        Map.entry(key("mermaid", DiagramType.SEQUENCE), "api/api-sequence"),
        Map.entry(key("markdown", DiagramType.C4_COMPONENT), "components/component-catalog"),
        Map.entry(key("markdown", DiagramType.DEPENDENCY_GRAPH), "dependencies/dependency-matrix"),
        Map.entry(key("markdown", DiagramType.API_CATALOG), "api/api-catalog"),
        Map.entry(key("markdown", DiagramType.ER_DIAGRAM), "data/entity-catalog"),
        Map.entry(key("markdown", DiagramType.MESSAGE_FLOW), "messaging/message-catalog"),
        Map.entry(key("sokrates", DiagramType.C4_COMPONENT), "integration/sokrates-scope")
    );

    /**
     * Parses a layout name from configuration.
     *
     * @param name layout name in any case; null means {@link #HIERARCHICAL}
     * @return the layout
     * @throws IllegalArgumentException if the name is unknown
     */
    public static OutputLayout fromName(String name) {
        return name == null ? HIERARCHICAL : valueOf(name.toUpperCase(Locale.ROOT));
    }

    /**
     * Returns the output path for a generated document.
     *
     * @param generatorId ID of the generator that created the document
     * @param type diagram type
     * @param diagram the generated document
     * @return path relative to the output directory
     */
    public String resolve(String generatorId, DiagramType type, GeneratedDiagram diagram) {
        String path = KNOWN_PATHS.getOrDefault(
            key(generatorId, type), directoryFor(type) + "/" + generatorId + "-" + diagram.name());
        if (this == FLAT) {
            path = path.substring(path.lastIndexOf('/') + 1);
        }
        return path + "." + diagram.fileExtension();
    }

    private static String key(String generatorId, DiagramType type) {
        return generatorId + ":" + type;
    }

    private static String directoryFor(DiagramType type) {
        return switch (type) {
            case C4_CONTEXT, C4_CONTAINER, DEPLOYMENT -> "overview";
            case C4_COMPONENT -> "components";
            case DEPENDENCY_GRAPH, PACKAGE_DEPENDENCIES -> "dependencies";
            case ER_DIAGRAM -> "data";
            case MESSAGE_FLOW -> "messaging";
            case API_CATALOG, SEQUENCE -> "api";
        };
    }
}
