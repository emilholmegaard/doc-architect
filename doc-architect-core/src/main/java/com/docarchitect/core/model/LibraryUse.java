package com.docarchitect.core.model;

import java.util.List;
import java.util.Objects;

/**
 * Where a component declares a library, and which of its files import it.
 *
 * @param library name as in the build file
 * @param version version as in the build file, or null
 * @param componentId component with the build file
 * @param declaredIn build file, relative to the project, or null if the library wasn't found in its text
 * @param line line in the build file, or 0
 * @param files number of files that import the library
 * @param examples the first files that import it, as {@code path:line}
 */
public record LibraryUse(String library, String version, String componentId, String declaredIn, int line, int files, List<String> examples) {

    /**
     * Validates the use.
     */
    public LibraryUse {
        Objects.requireNonNull(library, "library must not be null");
        Objects.requireNonNull(componentId, "componentId must not be null");
        examples = examples == null ? List.of() : List.copyOf(examples);
    }
}
