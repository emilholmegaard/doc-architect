package com.docarchitect.core.scanner.impl.java;

import com.docarchitect.core.scanner.base.AbstractJvmApiScanner;
import com.docarchitect.core.scanner.base.JvmAnnotations;
import com.docarchitect.core.util.Technologies;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Scanner for REST endpoints of Spring controllers in Kotlin.
 *
 * <p>{@link SpringRestApiScanner} reads the same annotations in Java, with a parser that can't read Kotlin.
 */
public class KotlinSpringApiScanner extends AbstractJvmApiScanner {

    private static final String REQUEST_MAPPING = "RequestMapping";
    private static final Map<String, String> MAPPINGS = Map.of(
        "GetMapping", "GET", "PostMapping", "POST", "PutMapping", "PUT",
        "DeleteMapping", "DELETE", "PatchMapping", "PATCH");
    private static final Pattern REQUEST_METHOD = Pattern.compile("\\b(GET|POST|PUT|DELETE|PATCH|HEAD|OPTIONS)\\b");

    @Override
    public String getId() {
        return "kotlin-spring-api";
    }

    @Override
    public String getDisplayName() {
        return "Kotlin Spring API Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.KOTLIN);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.kt");
    }

    @Override
    protected boolean usesFramework(String content) {
        return content.contains("org.springframework.web") || content.contains("org.springframework.stereotype.Controller");
    }

    @Override
    protected List<String> controllerPaths(JvmAnnotations.Type type) {
        if (type.annotation("RestController", "Controller").isEmpty()) {
            return List.of();
        }
        List<String> paths = type.annotation(REQUEST_MAPPING).map(mapping -> mapping.texts("value", "path")).orElse(List.of());
        return paths.isEmpty() ? List.of("") : paths;
    }

    @Override
    protected Optional<Route> route(JvmAnnotations.Annotation annotation) {
        List<String> paths = annotation.texts("value", "path");
        if (MAPPINGS.containsKey(annotation.name())) {
            return Optional.of(new Route(List.of(MAPPINGS.get(annotation.name())), paths));
        }
        if (!REQUEST_MAPPING.equals(annotation.name())) {
            return Optional.empty();
        }
        List<String> methods = annotation.source("method").map(source -> REQUEST_METHOD.matcher(source).results()
            .map(match -> match.group(1)).toList()).orElse(List.of());
        return Optional.of(new Route(methods.isEmpty() ? List.of("GET") : methods, paths));
    }
}
