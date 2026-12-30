package com.docarchitect.core.scanner;

import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.Dependency;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Recognizes dependencies on other modules of the same project.
 *
 * <p>In a build file, a sibling module looks the same as an external library. It is internal if
 * its coordinates are those of a scanned Maven, npm or Go module.
 */
public final class InternalDependencies {

    private static final String NPM = "npm";

    private final Map<String, String> idsByCoordinates = new HashMap<>();

    /**
     * Creates a lookup for the modules among the given components.
     *
     * @param components all components in the project
     */
    public InternalDependencies(List<Component> components) {
        for (Component component : components) {
            Map<String, String> metadata = component.metadata();
            if (metadata.containsKey("groupId")) {
                idsByCoordinates.put(metadata.get("groupId") + ":" + component.name(), component.id());
            } else if (metadata.containsKey("modulePath")) {
                idsByCoordinates.put(metadata.get("modulePath"), component.id());
            } else if (NPM.equals(component.technology())) {
                idsByCoordinates.put(component.name().startsWith("@") ? component.name() : NPM + ":" + component.name(),
                    component.id());
            }
        }
    }

    /**
     * Converts a dependency on a sibling module to a relationship.
     *
     * @param dependency a dependency from a build file
     * @return the relationship, or empty if the dependency is external
     */
    public Optional<Relationship> find(Dependency dependency) {
        String target = idsByCoordinates.getOrDefault(dependency.groupId() + ":" + dependency.artifactId(),
            idsByCoordinates.get(dependency.groupId() + "/" + dependency.artifactId()));
        if (target == null || target.equals(dependency.sourceComponentId())) {
            return Optional.empty();
        }
        return Optional.of(new Relationship(dependency.sourceComponentId(), target, RelationshipType.DEPENDS_ON,
            "Module dependency", null));
    }
}
