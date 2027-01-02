package com.docarchitect.core.model;

import java.util.List;
import java.util.Objects;

/**
 * A class, interface or similar type in the code, for the fourth level of the C4 model.
 *
 * @param id name of the type, with its file if the project has several types with this name
 * @param name name in the code
 * @param kind word in the code, such as {@code class} or {@code interface}
 * @param containerId container with the code, or null if it belongs to none
 * @param file path relative to the project
 * @param line line of the declaration
 * @param parents types that it extends or implements: IDs for types of the project, and names for others
 * @param uses IDs of other types of the project that its code names
 * @param fields fields and properties
 * @param methods methods
 */
public record CodeType(
    String id, String name, String kind, String containerId, String file, int line,
    List<String> parents, List<String> uses, List<Member> fields, List<Member> methods
) {

    /**
     * A field or method.
     *
     * @param name name; methods have their parameters after it
     * @param type type of the field or result, or null if the code doesn't say it
     */
    public record Member(String name, String type) {
    }

    /**
     * Validates the type.
     */
    public CodeType {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(name, "name must not be null");
        Objects.requireNonNull(file, "file must not be null");
        parents = parents == null ? List.of() : List.copyOf(parents);
        uses = uses == null ? List.of() : List.copyOf(uses);
        fields = fields == null ? List.of() : List.copyOf(fields);
        methods = methods == null ? List.of() : List.copyOf(methods);
    }
}
