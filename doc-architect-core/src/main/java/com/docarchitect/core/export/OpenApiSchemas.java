package com.docarchitect.core.export;

import com.docarchitect.core.model.ApiSchema;
import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.util.ApiSchemaLookup;
import com.docarchitect.core.util.TypeExpression;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Converts source code types to OpenAPI or AsyncAPI schemas and collects the named ones for {@code components/schemas}.
 */
final class OpenApiSchemas {

    private static final Set<String> NO_CONTENT = Set.of("void", "Void", "None", "Task", "ValueTask", "NoReturn", "Unit");
    /** Response types that say nothing about the content. */
    private static final Set<String> UNKNOWN_CONTENT = Set.of("IActionResult", "ActionResult", "IResult", "IHttpActionResult",
        "ResponseEntity", "Response");
    private static final Set<String> ANY = Set.of("Object", "object", "Any", "?", "dynamic", "JsonNode", "JsonElement");
    private static final Map<String, Map<String, Object>> SIMPLE_TYPES = new HashMap<>();

    static {
        simple("string", null, "String", "string", "str", "char", "Character", "CharSequence");
        simple("string", "date", "LocalDate", "DateOnly", "date");
        simple("string", "date-time", "Date", "DateTime", "DateTimeOffset", "LocalDateTime", "Instant", "ZonedDateTime",
            "OffsetDateTime", "Timestamp", "datetime");
        simple("string", "uuid", "UUID", "Guid");
        simple("string", "uri", "URI", "URL", "Uri", "HttpUrl", "AnyUrl");
        simple("string", "email", "EmailStr");
        simple("integer", "int32", "int", "Integer", "short", "Short", "byte", "Byte");
        simple("integer", "int64", "long", "Long");
        simple("integer", null, "BigInteger");
        simple("number", "float", "float", "Float");
        simple("number", "double", "double", "Double");
        simple("number", null, "BigDecimal", "decimal", "Decimal", "Number");
        simple("boolean", null, "boolean", "Boolean", "bool");
    }

    private final boolean isJsonSchema;
    private final ApiSchemaLookup lookup;
    private final Map<ApiSchema, String> names = new HashMap<>();
    private final Map<String, Object> components = new TreeMap<>();

    OpenApiSchemas(List<ApiSchema> schemas) {
        this(schemas, false);
    }

    /**
     * Creates a converter.
     *
     * @param schemas types of the project
     * @param isJsonSchema whether to write plain JSON Schema, where a nullable type is a choice between two types
     */
    OpenApiSchemas(List<ApiSchema> schemas, boolean isJsonSchema) {
        this.isJsonSchema = isJsonSchema;
        lookup = new ApiSchemaLookup(schemas);
        Map<String, List<ApiSchema>> byName = new TreeMap<>();
        schemas.forEach(schema -> byName.computeIfAbsent(schema.name(), key -> new ArrayList<>()).add(schema));
        byName.values().forEach(this::assignNames);
    }

    private static void simple(String type, String format, String... sourceTypes) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", type);
        if (format != null) {
            schema.put("format", format);
        }
        for (String sourceType : sourceTypes) {
            SIMPLE_TYPES.put(sourceType, schema);
        }
    }

    /** Adds the first directory that differs to types with the same name, for example the name of the service. */
    private void assignNames(List<ApiSchema> sameName) {
        if (sameName.size() == 1) {
            names.put(sameName.getFirst(), sameName.getFirst().name());
            return;
        }
        int common = sameName.stream()
            .mapToInt(schema -> ApiSchemaLookup.commonSegments(schema.sourceFile(), sameName.getFirst().sourceFile()))
            .min().orElse(0);
        for (ApiSchema schema : sameName) {
            String[] segments = schema.sourceFile().split("/");
            String name = componentName(schema.name() + "_" + segments[Math.min(common, segments.length - 1)]);
            names.put(schema, names.containsValue(name) ? componentName(schema.name() + "_" + schema.sourceFile()) : name);
        }
    }

    private static String componentName(String name) {
        return name.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    /**
     * Returns the schemas that converted types refer to.
     */
    Map<String, Object> components() {
        return components;
    }

    boolean isKnown(String type, String fromFile) {
        return TypeExpression.parse(type).names().anyMatch(name -> lookup.find(name, fromFile).isPresent());
    }

    /**
     * Converts the type of a response.
     *
     * @return the schema, or empty if there is no content or nothing is known about it
     */
    Optional<Map<String, Object>> response(String type, String fromFile) {
        TypeExpression expression = TypeExpression.parse(type);
        boolean hasNoSchema = !isKnown(type, fromFile) && (NO_CONTENT.contains(expression.name()) || UNKNOWN_CONTENT.contains(expression.name()));
        return hasNoSchema ? Optional.empty() : Optional.of(convert(expression, fromFile));
    }

    Map<String, Object> convert(String type, String fromFile) {
        return convert(TypeExpression.parse(type), fromFile);
    }

    private Map<String, Object> convert(TypeExpression type, String fromFile) {
        Map<String, Object> schema = convertNonNull(type, fromFile);
        if (!type.nullable() || schema.isEmpty()) {
            return schema;
        }
        if (isJsonSchema) {
            return Map.of("oneOf", List.of(schema, Map.of("type", "null")));
        }
        Map<String, Object> nullable = new LinkedHashMap<>();
        if (schema.containsKey("$ref")) {
            // OpenAPI 3.0 ignores everything next to a $ref
            nullable.put("allOf", List.of(schema));
        } else {
            nullable.putAll(schema);
        }
        nullable.put("nullable", true);
        return nullable;
    }

    private Map<String, Object> convertNonNull(TypeExpression type, String fromFile) {
        if (type.isCollection()) {
            return array(type, fromFile);
        }
        if (type.isMap()) {
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            if (type.arguments().size() == 2) {
                schema.put("additionalProperties", convert(type.arguments().getLast(), fromFile));
            }
            return schema;
        }
        Optional<ApiSchema> known = lookup.find(type.name(), fromFile);
        if (known.isPresent()) {
            return reference(known.get());
        }
        if (SIMPLE_TYPES.containsKey(type.name())) {
            return SIMPLE_TYPES.get(type.name());
        }
        if (ANY.contains(type.name())) {
            return Map.of();
        }
        if (type.name().equals("Union") && !type.arguments().isEmpty()) {
            return Map.of("anyOf", type.arguments().stream().map(argument -> convert(argument, fromFile)).toList());
        }
        return Map.of("title", text(type));
    }

    private Map<String, Object> array(TypeExpression type, String fromFile) {
        Map<String, Object> schema = new LinkedHashMap<>();
        if (type.arguments().size() == 1 && Set.of("byte", "Byte").contains(type.arguments().getFirst().name())) {
            schema.put("type", "string");
            schema.put("format", "byte");
            return schema;
        }
        schema.put("type", "array");
        schema.put("items", type.arguments().isEmpty() ? Map.of() : convert(type.arguments().getFirst(), fromFile));
        return schema;
    }

    private static String text(TypeExpression type) {
        return type.arguments().isEmpty() ? type.name()
            : type.name() + "<" + String.join(", ", type.arguments().stream().map(OpenApiSchemas::text).toList()) + ">";
    }

    private Map<String, Object> reference(ApiSchema schema) {
        String name = names.get(schema);
        if (!components.containsKey(name)) {
            Map<String, Object> component = new LinkedHashMap<>();
            // Types can refer to each other, so the name is taken before the fields are converted
            components.put(name, component);
            describe(schema, component);
        }
        return Map.of("$ref", "#/components/schemas/" + name);
    }

    private void describe(ApiSchema schema, Map<String, Object> component) {
        if (!schema.values().isEmpty()) {
            if (schema.sourceFile().endsWith(".cs")) {
                // ASP.NET Core writes numbers or names, depending on its settings
                component.put("description", "One of " + String.join(", ", schema.values()));
            } else if (schema.values().stream().allMatch(value -> value.matches("-?\\d{1,9}"))) {
                component.put("type", "integer");
                component.put("enum", schema.values().stream().map(Integer::valueOf).toList());
            } else {
                component.put("type", "string");
                component.put("enum", schema.values());
            }
            return;
        }
        Map<String, Object> properties = new LinkedHashMap<>();
        schema.fields().forEach(field -> properties.put(field.name(), convert(field.dataType(), schema.sourceFile())));
        component.put("type", "object");
        component.put("properties", properties);
        List<String> required = schema.fields().stream().filter(field -> !field.nullable()).map(DataEntity.Field::name).toList();
        if (!required.isEmpty()) {
            component.put("required", required);
        }
    }
}
