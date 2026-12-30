package com.docarchitect.core.export;

import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.ApiType;
import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.model.Component;
import com.docarchitect.core.util.TypeExpression;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Exports discovered REST endpoints as an OpenAPI 3.0 document.
 *
 * <p>Request and response types that the scanners found the fields of become schemas in {@code components/schemas}. For
 * other types, only the name is exported, as the title of the schema.</p>
 */
public final class OpenApiExporter {

    private static final Set<String> HTTP_METHODS =
        Set.of("get", "put", "post", "delete", "options", "head", "patch", "trace");
    private static final Set<String> METHODS_WITH_BODY = Set.of("put", "post", "patch");

    private static final Pattern TYPED_PATH_VARIABLE = Pattern.compile("<(?:\\w+:)?(\\w+)>");
    private static final Pattern COLON_PATH_VARIABLE = Pattern.compile("(?<=/):(\\w+)");
    private static final Pattern CONSTRAINED_PATH_VARIABLE = Pattern.compile("\\{\\**(\\w+)[^}]*}");
    private static final Pattern PATH_VARIABLE = Pattern.compile("\\{(\\w+)}");
    private static final Pattern PARAMETER_GROUP = Pattern.compile("(?s)(Path|Query|Header|Body):\\s+(.*)");
    private static final Pattern ANNOTATED_PARAMETER = Pattern.compile("(?s)(\\w+):(\\w+):(\\S.*)");
    private static final Map<String, String> KINDS = Map.of("PathVariable", "Path", "RequestParam", "Query", "RequestBody", "Body");

    /**
     * General information about the API.
     *
     * @param title title of the document, or null to use the name of the project
     * @param version version of the API, or null to use the version of the project
     * @param description description of the API, or null for none
     */
    public record Info(String title, String version, String description) {}

    /** A parameter of an endpoint. The type is null if it isn't known. */
    private record Parameter(String kind, String name, String type) {}

    private OpenApiExporter() {
        // Utility class
    }

    /**
     * Creates an OpenAPI document for the model's REST endpoints.
     *
     * @param model the architecture model
     * @param asJson true for JSON, false for YAML
     * @return OpenAPI document
     */
    public static String export(ArchitectureModel model, boolean asJson) {
        return export(model, new Info(null, null, null), asJson);
    }

    /**
     * Creates an OpenAPI document for the model's REST endpoints.
     *
     * @param model the architecture model
     * @param info title, version and description of the API
     * @param asJson true for JSON, false for YAML
     * @return OpenAPI document
     */
    public static String export(ArchitectureModel model, Info info, boolean asJson) {
        OpenApiSchemas schemas = new OpenApiSchemas(model.apiSchemas());
        Map<String, Map<String, Object>> paths = new TreeMap<>();
        List<ApiEndpoint> endpoints = model.apiEndpoints().stream()
            .filter(endpoint -> endpoint.type() == ApiType.REST && endpoint.method() != null)
            .sorted(Comparator.comparing(ApiEndpoint::toString))
            .toList();
        for (ApiEndpoint endpoint : endpoints) {
            String method = endpoint.method().toLowerCase(Locale.ROOT);
            if (HTTP_METHODS.contains(method)) {
                String path = normalizePath(endpoint.path());
                paths.computeIfAbsent(path, key -> new TreeMap<>())
                    .putIfAbsent(method, operation(model, schemas, endpoint, path, method));
            }
        }

        Map<String, Object> document = new LinkedHashMap<>();
        document.put("openapi", "3.0.3");
        Map<String, Object> information = new LinkedHashMap<>();
        information.put("title", info.title() != null ? info.title() : model.projectName());
        information.put("version", info.version() != null ? info.version() : model.projectVersion());
        if (info.description() != null) {
            information.put("description", info.description());
        }
        document.put("info", information);
        document.put("paths", paths);
        if (!schemas.components().isEmpty()) {
            document.put("components", Map.of("schemas", schemas.components()));
        }
        return serialize(document, asJson);
    }

    /** Writes a document as YAML or JSON. */
    static String serialize(Map<String, Object> document, boolean asJson) {
        try {
            ObjectMapper mapper = asJson
                ? new ObjectMapper()
                : new ObjectMapper(new YAMLFactory().disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
                    .enable(YAMLGenerator.Feature.ALWAYS_QUOTE_NUMBERS_AS_STRINGS));
            return mapper.writerWithDefaultPrettyPrinter().writeValueAsString(document).stripTrailing() + "\n";
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize API document", e);
        }
    }

    private static String normalizePath(String path) {
        String result = TYPED_PATH_VARIABLE.matcher(path).replaceAll("{$1}");
        result = COLON_PATH_VARIABLE.matcher(result).replaceAll("{$1}");
        result = CONSTRAINED_PATH_VARIABLE.matcher(result).replaceAll("{$1}");
        int query = result.indexOf('?');
        if (query >= 0) {
            result = result.substring(0, query);
        }
        return result.startsWith("/") ? result : "/" + result;
    }

    private static Map<String, Object> operation(
        ArchitectureModel model, OpenApiSchemas schemas, ApiEndpoint endpoint, String path, String method
    ) {
        String sourceFile = model.components().stream().filter(component -> component.id().equals(endpoint.componentId()))
            .map(component -> component.metadata().get("sourceFile")).filter(Objects::nonNull).findFirst().orElse(null);
        List<Parameter> known = parameters(endpoint.requestSchema());
        Map<String, Object> operation = new LinkedHashMap<>();
        operation.put("tags", List.of(componentName(model, endpoint.componentId())));
        if (endpoint.description() != null) {
            operation.put("summary", endpoint.description());
        }

        Map<String, Object> parameters = new LinkedHashMap<>();
        Matcher variables = PATH_VARIABLE.matcher(path);
        while (variables.find()) {
            String name = variables.group(1);
            String type = known.stream().filter(parameter -> parameter.kind().equals("Path") && parameter.name().equals(name))
                .map(Parameter::type).filter(Objects::nonNull).findFirst().orElse("String");
            parameters.putIfAbsent("path:" + name, parameter(name, "path", schemas.convert(type, sourceFile)));
        }
        known.stream().filter(parameter -> parameter.kind().equals("Query"))
            .forEach(parameter -> parameters.putIfAbsent("query:" + parameter.name(), parameter(parameter.name(), "query",
                parameter.type() == null ? Map.of() : schemas.convert(parameter.type(), sourceFile))));
        if (!parameters.isEmpty()) {
            operation.put("parameters", List.copyOf(parameters.values()));
        }

        if (METHODS_WITH_BODY.contains(method)) {
            Map<String, Object> body = body(schemas, known, sourceFile);
            if (body != null) {
                operation.put("requestBody", Map.of("content", jsonContent(body)));
            }
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("description", "Response");
        if (endpoint.responseSchema() != null && !endpoint.responseSchema().isBlank()) {
            schemas.response(endpoint.responseSchema(), sourceFile)
                .ifPresent(schema -> response.put("content", jsonContent(schema)));
        }
        operation.put("responses", Map.of("default", response));
        return operation;
    }

    private static Map<String, Object> parameter(String name, String location, Map<String, Object> schema) {
        Map<String, Object> parameter = new LinkedHashMap<>();
        parameter.put("name", name);
        parameter.put("in", location);
        if (location.equals("path")) {
            parameter.put("required", true);
        }
        parameter.put("schema", schema);
        return parameter;
    }

    /**
     * Reads the request description of a scanner, such as {@code PathVariable:id:Long, RequestBody:user:User},
     * {@code Path: id: int; Body: user: User} or just the name of the body type.
     */
    private static List<Parameter> parameters(String requestSchema) {
        List<Parameter> parameters = new ArrayList<>();
        if (requestSchema == null || requestSchema.isBlank()) {
            return parameters;
        }
        if (!requestSchema.contains(":")) {
            return List.of(new Parameter("Body", "body", requestSchema));
        }
        for (String group : TypeExpression.split(requestSchema, ';')) {
            Matcher matcher = PARAMETER_GROUP.matcher(group);
            if (matcher.matches()) {
                for (String parameter : TypeExpression.split(matcher.group(2), ',')) {
                    int colon = parameter.indexOf(':');
                    parameters.add(new Parameter(matcher.group(1), colon < 0 ? parameter : parameter.substring(0, colon).strip(),
                        colon < 0 ? null : parameter.substring(colon + 1).strip()));
                }
                continue;
            }
            for (String parameter : TypeExpression.split(group, ',')) {
                Matcher annotated = ANNOTATED_PARAMETER.matcher(parameter);
                if (annotated.matches()) {
                    parameters.add(new Parameter(KINDS.getOrDefault(annotated.group(1), annotated.group(1)),
                        annotated.group(2), annotated.group(3)));
                }
            }
        }
        return parameters;
    }

    /** Returns the schema of the body. Several parameters with known types form one object, as in FastAPI. */
    private static Map<String, Object> body(OpenApiSchemas schemas, List<Parameter> parameters, String sourceFile) {
        List<Parameter> candidates = parameters.stream()
            .filter(parameter -> parameter.kind().equals("Body") && parameter.type() != null).toList();
        List<Parameter> known = candidates.stream()
            .filter(parameter -> schemas.isKnown(parameter.type(), sourceFile)).toList();
        if (known.size() > 1) {
            Map<String, Object> properties = new LinkedHashMap<>();
            known.forEach(parameter -> properties.put(parameter.name(), schemas.convert(parameter.type(), sourceFile)));
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            schema.put("properties", properties);
            return schema;
        }
        // A type without known fields can be an injected service, so known types come first
        return Stream.concat(known.stream(), candidates.stream()).findFirst()
            .map(parameter -> schemas.convert(parameter.type(), sourceFile)).orElse(null);
    }

    private static Map<String, Object> jsonContent(Map<String, Object> schema) {
        return Map.of("application/json", Map.of("schema", schema));
    }

    private static String componentName(ArchitectureModel model, String componentId) {
        return model.components().stream()
            .filter(component -> component.id().equals(componentId))
            .map(Component::name)
            .findFirst()
            .orElse(componentId);
    }
}
