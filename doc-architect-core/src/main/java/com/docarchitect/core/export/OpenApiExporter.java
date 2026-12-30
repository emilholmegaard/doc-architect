package com.docarchitect.core.export;

import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.ApiType;
import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.model.Component;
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
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Exports discovered REST endpoints as an OpenAPI 3.0 document.
 *
 * <p>Scanners record the names of request and response types but not their fields, so the names
 * are exported as schema titles.
 */
public final class OpenApiExporter {

    private static final Set<String> HTTP_METHODS =
        Set.of("get", "put", "post", "delete", "options", "head", "patch", "trace");
    private static final Set<String> METHODS_WITH_BODY = Set.of("put", "post", "patch");

    private static final Pattern TYPED_PATH_VARIABLE = Pattern.compile("<(?:\\w+:)?(\\w+)>");
    private static final Pattern COLON_PATH_VARIABLE = Pattern.compile("(?<=/):(\\w+)");
    private static final Pattern CONSTRAINED_PATH_VARIABLE = Pattern.compile("\\{\\**(\\w+)[^}]*}");
    private static final Pattern PATH_VARIABLE = Pattern.compile("\\{(\\w+)}");
    private static final Pattern BODY_TYPE = Pattern.compile("Body:\\s*\\w+:\\s*([^,;<]+(?:<[^;]*>)?)");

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
                    .putIfAbsent(method, operation(model, endpoint, path, method));
            }
        }

        Map<String, Object> document = new LinkedHashMap<>();
        document.put("openapi", "3.0.3");
        document.put("info", Map.of("title", model.projectName(), "version", model.projectVersion()));
        document.put("paths", paths);
        try {
            ObjectMapper mapper = asJson
                ? new ObjectMapper()
                : new ObjectMapper(new YAMLFactory().disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER));
            return mapper.writerWithDefaultPrettyPrinter().writeValueAsString(document).stripTrailing() + "\n";
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize OpenAPI document", e);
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
        ArchitectureModel model, ApiEndpoint endpoint, String path, String method
    ) {
        Map<String, Object> operation = new LinkedHashMap<>();
        operation.put("tags", List.of(componentName(model, endpoint.componentId())));
        if (endpoint.description() != null) {
            operation.put("summary", endpoint.description());
        }

        List<Object> parameters = new ArrayList<>();
        Matcher variables = PATH_VARIABLE.matcher(path);
        while (variables.find()) {
            Map<String, Object> parameter = new LinkedHashMap<>();
            parameter.put("name", variables.group(1));
            parameter.put("in", "path");
            parameter.put("required", true);
            parameter.put("schema", Map.of("type", "string"));
            if (!parameters.contains(parameter)) {
                parameters.add(parameter);
            }
        }
        if (!parameters.isEmpty()) {
            operation.put("parameters", parameters);
        }

        String bodyType = METHODS_WITH_BODY.contains(method) ? bodyType(endpoint.requestSchema()) : null;
        if (bodyType != null) {
            operation.put("requestBody", Map.of("content", jsonContent(bodyType)));
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("description", "Response");
        if (endpoint.responseSchema() != null && !endpoint.responseSchema().isBlank()) {
            response.put("content", jsonContent(endpoint.responseSchema()));
        }
        operation.put("responses", Map.of("default", response));
        return operation;
    }

    private static String bodyType(String requestSchema) {
        if (requestSchema == null || requestSchema.isBlank()) {
            return null;
        }
        Matcher body = BODY_TYPE.matcher(requestSchema);
        if (body.find()) {
            return body.group(1).trim();
        }
        // Text such as "PathVariable:id:Long" or "Query: page: int" describes parameters and not a body
        return requestSchema.contains(":") ? null : requestSchema;
    }

    private static Map<String, Object> jsonContent(String typeName) {
        return Map.of("application/json", Map.of("schema", Map.of("title", typeName)));
    }

    private static String componentName(ArchitectureModel model, String componentId) {
        return model.components().stream()
            .filter(component -> component.id().equals(componentId))
            .map(Component::name)
            .findFirst()
            .orElse(componentId);
    }
}
