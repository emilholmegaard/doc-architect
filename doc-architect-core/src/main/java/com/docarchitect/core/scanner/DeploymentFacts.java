package com.docarchitect.core.scanner;

import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.Relationship;

import java.util.List;
import java.util.Objects;

/**
 * What one scanner knows about the parts of the system that run.
 *
 * <p>Scanners for a technology report facts in this form, which is the same for all technologies.
 * {@link com.docarchitect.core.scanner.deployment.DeploymentBuilder} combines the facts of all scanners, so it can
 * connect services that are written in different languages.</p>
 *
 * @param containers containers that deployment files declare. The type is UNKNOWN if the code or image decides it, and
 *     the technology is the image
 * @param relationships references between the declared containers, by their IDs
 * @param evidence files that show that code runs on its own
 */
public record DeploymentFacts(List<Component> containers, List<Relationship> relationships, List<Evidence> evidence) {

    /** Metadata key for the ports of a container on a developer's computer, separated by commas. */
    public static final String PORTS = "ports";

    /** Metadata key for the names that other containers use to reach a container, separated by commas. */
    public static final String HOSTS = "hosts";

    /** What a file says about the service or library it belongs to. */
    public enum Kind {
        /** A framework shows that this is a service or an app. */
        SERVICE,
        /** The code can be started, but may only be a tool. */
        PROGRAM,
        /** The code starts a server, which can also be part of a library. */
        SERVER,
        /** People see pages of this code in a browser or an app. */
        USER_INTERFACE,
        /** The code becomes a Docker image. */
        DOCKERFILE,
        /** Only starts the other parts during development. */
        ORCHESTRATOR
    }

    /**
     * One file that says something about how the code runs.
     *
     * @param file source file relative to the project
     * @param kind what the file shows
     * @param technology name of the framework or language, or null if the file doesn't say it
     */
    public record Evidence(String file, Kind kind, String technology) {
        /**
         * Compact constructor with validation.
         */
        public Evidence {
            Objects.requireNonNull(file, "file must not be null");
            Objects.requireNonNull(kind, "kind must not be null");
        }
    }

    /**
     * Compact constructor with defaults.
     */
    public DeploymentFacts {
        containers = containers == null ? List.of() : List.copyOf(containers);
        relationships = relationships == null ? List.of() : List.copyOf(relationships);
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }

    /**
     * Returns facts that say nothing.
     *
     * @return empty facts
     */
    public static DeploymentFacts empty() {
        return new DeploymentFacts(null, null, null);
    }

    /**
     * Tells whether a scanner found nothing about the deployment.
     *
     * @return true if there are no facts
     */
    public boolean isEmpty() {
        return containers.isEmpty() && evidence.isEmpty();
    }
}
