package com.docarchitect.core.model;

import java.util.List;

/**
 * What runs when the system is deployed: services, apps, databases, caches, message brokers and external systems.
 *
 * <p>These are the containers of the C4 model, and not only Docker containers. Each one is a {@link Component}. Its
 * {@code repository} is the directory with its code, or null if the project has no code for it. It is
 * also null for other processes of a service, such as its queue workers.</p>
 *
 * @param containers everything that runs, including external systems ({@link ComponentType#EXTERNAL})
 * @param relationships how the containers use each other. The IDs are those of the containers. Messages go from the
 *     service to the broker, also if the service receives them ({@link RelationshipType#SUBSCRIBES})
 * @param traces where the relationships were found
 */
public record Deployment(List<Component> containers, List<Relationship> relationships, List<Trace> traces) {

    /** Metadata key of the file that declares the container. */
    public static final String SOURCE = "source";
    /** Metadata key for containers that people use directly, with the value "true". */
    public static final String ENTRY_POINT = "entryPoint";
    /** Metadata key for the name of the repository with the code, in a project with several repositories. */
    public static final String REPOSITORY = "repositoryName";

    /**
     * Compact constructor with defaults.
     */
    public Deployment {
        containers = containers == null ? List.of() : List.copyOf(containers);
        relationships = relationships == null ? List.of() : List.copyOf(relationships);
        traces = traces == null ? List.of() : List.copyOf(traces);
    }

    /**
     * Creates a deployment without traces.
     *
     * @param containers what runs
     * @param relationships how they use each other
     */
    public Deployment(List<Component> containers, List<Relationship> relationships) {
        this(containers, relationships, List.of());
    }

    /**
     * Returns a deployment without containers.
     *
     * @return empty deployment
     */
    public static Deployment empty() {
        return new Deployment(List.of(), List.of());
    }

    /**
     * Tells whether nothing that runs was found.
     *
     * @return true if there are no containers
     */
    public boolean isEmpty() {
        return containers.isEmpty();
    }
}
