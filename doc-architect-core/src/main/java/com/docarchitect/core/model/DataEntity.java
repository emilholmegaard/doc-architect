package com.docarchitect.core.model;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Objects;

/**
 * Represents a data entity (database table, document collection, etc.).
 *
 * @param componentId component that owns or uses this entity
 * @param name entity name (table name, collection name)
 * @param type entity type (table, collection, view, etc.)
 * @param fields list of field/column definitions
 * @param primaryKey primary key field(s)
 * @param description optional description
 * @param indexes indexes that the code or a migration has
 * @param source file that defines the entity, relative to the project, or null
 */
public record DataEntity(
    String componentId,
    String name,
    String type,
    List<Field> fields,
    String primaryKey,
    String description,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Index> indexes,
    String source
) {
    /**
     * Compact constructor with validation.
     */
    public DataEntity {
        Objects.requireNonNull(componentId, "componentId must not be null");
        Objects.requireNonNull(name, "name must not be null");
        if (fields == null) {
            fields = List.of();
        }
        indexes = indexes == null ? List.of() : List.copyOf(indexes);
    }

    /**
     * Creates an entity without indexes, in an unknown file.
     *
     * @param componentId unique ID of the entity
     * @param name name of the table or collection
     * @param type for example "table" or "collection"
     * @param fields columns
     * @param primaryKey columns of the primary key, or null
     * @param description optional description
     */
    public DataEntity(String componentId, String name, String type, List<Field> fields, String primaryKey, String description) {
        this(componentId, name, type, fields, primaryKey, description, List.of(), null);
    }

    /**
     * Returns this entity with the file that defines it.
     *
     * @param file path relative to the project, with slashes
     * @return a copy
     */
    public DataEntity withSource(String file) {
        return new DataEntity(componentId, name, type, fields, primaryKey, description, indexes, file);
    }

    /**
     * Returns this entity with other indexes.
     *
     * @param newIndexes indexes
     * @return a copy
     */
    public DataEntity withIndexes(List<Index> newIndexes) {
        return new DataEntity(componentId, name, type, fields, primaryKey, description, newIndexes, source);
    }

    /**
     * An index. Most of them make queries faster, and unique ones also protect the data.
     *
     * @param fields names of the columns in order
     * @param unique whether two rows can't have the same values
     */
    public record Index(List<String> fields, boolean unique) {
        public Index {
            fields = List.copyOf(fields);
        }
    }

    /**
     * Represents a field/column in a data entity.
     *
     * @param name field name
     * @param dataType field data type
     * @param nullable whether field can be null
     * @param description optional description
     * @param fields fields of a document or object inside this field
     */
    public record Field(
        String name,
        String dataType,
        boolean nullable,
        String description,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Field> fields
    ) {
        public Field {
            Objects.requireNonNull(name, "name must not be null");
            Objects.requireNonNull(dataType, "dataType must not be null");
            fields = fields == null ? List.of() : List.copyOf(fields);
        }

        /**
         * Creates a field with a simple value.
         *
         * @param name field name
         * @param dataType field data type
         * @param nullable whether field can be null
         * @param description optional description
         */
        public Field(String name, String dataType, boolean nullable, String description) {
            this(name, dataType, nullable, description, List.of());
        }
    }
}
