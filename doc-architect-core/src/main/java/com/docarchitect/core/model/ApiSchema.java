package com.docarchitect.core.model;

import java.util.List;
import java.util.Objects;

/**
 * A type that API endpoints receive or return, with its fields or, for an enum, its values.
 *
 * @param name simple name of the type
 * @param sourceFile file that declares the type, relative to the project. It separates types with the same name
 * @param fields fields as they appear in JSON, including inherited ones. A nullable field can be left out
 * @param values values of an enum, otherwise empty
 */
public record ApiSchema(String name, String sourceFile, List<DataEntity.Field> fields, List<String> values) {

    /** Checks required values and replaces missing lists with empty ones. */
    public ApiSchema {
        Objects.requireNonNull(name, "name must not be null");
        Objects.requireNonNull(sourceFile, "sourceFile must not be null");
        fields = fields == null ? List.of() : List.copyOf(fields);
        values = values == null ? List.of() : List.copyOf(values);
    }
}
