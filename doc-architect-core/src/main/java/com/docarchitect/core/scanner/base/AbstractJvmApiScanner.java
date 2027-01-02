package com.docarchitect.core.scanner.base;

import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.ApiType;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Base class for scanners that find REST endpoints by annotations on Java or Kotlin classes.
 *
 * <p>Subclasses say which files to read and what the annotations of a framework mean. A controller also has the
 * endpoints that are declared in its interfaces, which is how Micronaut and OpenAPI generators share an API between
 * the service and its clients.
 */
public abstract class AbstractJvmApiScanner extends AbstractScanner {

    private static final int PRIORITY = 50;

    /**
     * What a method annotation says about an endpoint.
     *
     * @param methods HTTP methods
     * @param paths paths after the path of the class; empty if the annotation has none
     */
    public record Route(List<String> methods, List<String> paths) {
    }

    /**
     * Checks if a file can have controllers or their interfaces.
     *
     * @param content source code
     * @return true to read the file
     */
    protected abstract boolean usesFramework(String content);

    /**
     * Returns the paths of a class.
     *
     * @param type a class or interface
     * @return paths, with one empty text if it has no path of its own; empty if the class isn't a controller
     */
    protected abstract List<String> controllerPaths(JvmAnnotations.Type type);

    /**
     * Returns what an annotation says about an endpoint.
     *
     * @param annotation annotation of a method
     * @return the route, or empty for other annotations
     */
    protected abstract Optional<Route> route(JvmAnnotations.Annotation annotation);

    @Override
    public int getPriority() {
        return PRIORITY;
    }

    @Override
    public boolean appliesTo(ScanContext context) {
        return files(context).stream().anyMatch(file -> usesFramework(read(file)));
    }

    @Override
    public ScanResult scan(ScanContext context) {
        List<JvmAnnotations.Type> types = files(context).stream()
            .map(this::read)
            .filter(this::usesFramework)
            .flatMap(content -> JvmAnnotations.read(content).stream())
            .toList();
        Map<String, JvmAnnotations.Type> byName = new HashMap<>();
        types.forEach(type -> byName.putIfAbsent(type.name(), type));

        List<ApiEndpoint> endpoints = new ArrayList<>();
        for (JvmAnnotations.Type type : types) {
            List<String> paths = controllerPaths(type);
            if (!paths.isEmpty()) {
                methods(type, byName, new HashSet<>()).forEach(method ->
                    endpoints.addAll(endpoints(type, paths, method)));
            }
        }
        log.info("Found {} endpoints in {} types", endpoints.size(), types.size());
        return buildSuccessResult(List.of(), List.of(), endpoints.stream().distinct().toList(),
            List.of(), List.of(), List.of(), List.of());
    }

    private List<ApiEndpoint> endpoints(JvmAnnotations.Type type, List<String> basePaths, JvmAnnotations.Method method) {
        List<ApiEndpoint> endpoints = new ArrayList<>();
        method.annotations().stream().flatMap(annotation -> route(annotation).stream()).forEach(route -> {
            for (String base : basePaths) {
                for (String end : route.paths().isEmpty() ? List.of("") : route.paths()) {
                    String path = RouteGroups.join(base, end.equals("/") && !base.isEmpty() ? "" : end);
                    for (String httpMethod : route.methods()) {
                        endpoints.add(new ApiEndpoint(type.qualifiedName(), ApiType.REST,
                            path.startsWith("/") ? path : "/" + path, httpMethod,
                            type.qualifiedName() + "." + method.name(), null, null, null));
                    }
                }
            }
        });
        return endpoints;
    }

    /** Returns the methods of a type and of the types it extends, except the ones that it declares again itself. */
    private Collection<JvmAnnotations.Method> methods(
        JvmAnnotations.Type type, Map<String, JvmAnnotations.Type> types, Set<String> visited
    ) {
        List<JvmAnnotations.Method> methods = new ArrayList<>(type.methods().stream()
            .filter(method -> method.annotations().stream().anyMatch(annotation -> route(annotation).isPresent())).toList());
        Set<String> own = new HashSet<>(methods.stream().map(JvmAnnotations.Method::name).toList());
        if (visited.add(type.name())) {
            type.supertypes().stream().filter(types::containsKey)
                .flatMap(name -> methods(types.get(name), types, visited).stream())
                .filter(method -> !own.contains(method.name()))
                .forEach(methods::add);
        }
        return methods;
    }

    private List<Path> files(ScanContext context) {
        return getSupportedFilePatterns().stream().flatMap(context::findFiles).distinct().sorted().toList();
    }

    private String read(Path file) {
        try {
            return readFileContent(file);
        } catch (IOException e) {
            log.debug("Failed to read file: {}", file);
            return "";
        }
    }
}
