package com.docarchitect.core.util;

import com.docarchitect.core.model.ApiSchema;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Finds the schema that a type name refers to.
 *
 * <p>Several services can have a type with the same name. The closest one in the directory tree is then used. If two
 * are equally close, the name is ambiguous and nothing is found.</p>
 */
public final class ApiSchemaLookup {

    private final Map<String, List<ApiSchema>> schemas;

    /**
     * Creates a lookup.
     *
     * @param schemas all schemas of a model
     */
    public ApiSchemaLookup(List<ApiSchema> schemas) {
        this.schemas = schemas.stream().collect(Collectors.groupingBy(ApiSchema::name));
    }

    /**
     * Finds a schema.
     *
     * @param name simple name of a type
     * @param fromFile file that uses the type, or null if it isn't known
     * @return the schema, or empty if the name is unknown or ambiguous
     */
    public Optional<ApiSchema> find(String name, String fromFile) {
        List<ApiSchema> candidates = schemas.getOrDefault(name, List.of());
        if (candidates.size() < 2) {
            return candidates.stream().findFirst();
        }
        if (fromFile == null) {
            return Optional.empty();
        }
        int closest = candidates.stream().mapToInt(schema -> commonSegments(schema.sourceFile(), fromFile)).max().orElse(0);
        List<ApiSchema> best = candidates.stream()
            .filter(schema -> commonSegments(schema.sourceFile(), fromFile) == closest)
            .sorted(Comparator.comparing(ApiSchema::sourceFile)).toList();
        return best.size() == 1 ? Optional.of(best.getFirst()) : Optional.empty();
    }

    /**
     * Counts the directories and file names that two paths have in common, from the start.
     *
     * @param first path with forward slashes
     * @param second path with forward slashes
     * @return number of equal leading segments
     */
    public static int commonSegments(String first, String second) {
        String[] left = first.split("/");
        String[] right = second.split("/");
        int common = 0;
        while (common < Math.min(left.length, right.length) && left[common].equals(right[common])) {
            common++;
        }
        return common;
    }
}
