package com.docarchitect.core.scanner.impl.php;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.ApiType;
import com.docarchitect.core.scanner.ApplicabilityStrategies;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScannerApplicabilityStrategy;
import com.docarchitect.core.scanner.base.AbstractScanner;
import com.docarchitect.core.scanner.impl.php.PhpClasses.Annotation;
import com.docarchitect.core.scanner.impl.php.PhpClasses.Member;
import com.docarchitect.core.scanner.impl.php.PhpClasses.PhpClass;
import com.docarchitect.core.util.Technologies;

/**
 * Scanner for Symfony REST endpoints in PHP source files.
 *
 * <p>Parses Symfony route annotations and attributes to extract API endpoints.
 * Supports both PHP 8 attributes and legacy Doctrine annotations.
 *
 * <p><b>Supported Patterns - PHP 8 Attributes</b></p>
 * <ul>
 *   <li>{@code #[Route('/api/users', methods: ['GET'])]} - Route with methods</li>
 *   <li>{@code #[Route('/api/users/{id}', name: 'user_show')]} - Route with name</li>
 *   <li>{@code #[Route('/api/users', methods: ['GET', 'POST'])]} - Multiple methods</li>
 * </ul>
 *
 * <p><b>Supported Patterns - Doctrine Annotations (Legacy)</b></p>
 * <ul>
 *   <li>{@code @Route("/api/users", methods={"GET"})} - Route with methods</li>
 *   <li>{@code @Route("/api/users/{id}", name="user_show")} - Route with name</li>
 * </ul>
 *
 * <p><b>Path Parameter Extraction</b></p>
 * <ul>
 *   <li>Required parameters: {@code {id}}, {@code {slug}}</li>
 *   <li>Parameters with requirements: {@code {id<\d+>}}</li>
 * </ul>
 *
 * <p><b>Prefixes</b></p>
 * <p>The route of the class comes before the routes of its methods. {@code config/routes.yaml} can put a path before all routes
 * of a directory, and can have routes itself.</p>
 *
 * @see ApiEndpoint
 * @since 1.0.0
 */public class SymfonyApiScanner extends AbstractScanner {

    private static final String PHP_FILES = "**/*.php";
    private static final List<String> ROUTE_FILES = List.of("config/routes/*.yaml", "**/config/routes/*.yaml",
        "config/routes.yaml", "**/config/routes.yaml", "config/routes.yml", "**/config/routes.yml");
    private static final String ROUTE = "Route";
    private static final String DEFAULT_METHOD = "GET";
    private static final Pattern PARAMETER = Pattern.compile("\\{!?([a-zA-Z_]\\w*)[^}]*\\}");

    @Override
    public String getId() {
        return "symfony-api";
    }

    @Override
    public String getDisplayName() {
        return "Symfony API Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.PHP);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of(PHP_FILES);
    }

    @Override
    public int getPriority() {
        return 50;
    }

    @Override
    public ScannerApplicabilityStrategy getApplicabilityStrategy() {
        return ApplicabilityStrategies.hasFiles(PHP_FILES)
            .and(ApplicabilityStrategies.hasDependency("symfony")
                .or(ApplicabilityStrategies.hasFileContaining(
                    "use Symfony\\Component\\Routing\\Annotation\\Route",
                    "use Symfony\\Component\\Routing\\Attribute\\Route",
                    "#[Route(",
                    "@Route("
                )));
    }

    @Override
    public ScanResult scan(ScanContext context) {
        List<ApiEndpoint> endpoints = new ArrayList<>();
        SymfonyImports imports = new SymfonyImports(ROUTE_FILES.stream().flatMap(pattern -> context.findFiles(pattern).sorted()).distinct().toList());
        for (Path file : context.findFiles(PHP_FILES).sorted().toList()) {
            try {
                String content = readFileContent(file);
                if (content.contains("#[" + ROUTE) || content.contains("@" + ROUTE) || content.contains("Routing\\")) {
                    PhpClasses.read(content).forEach(type -> imports.prefixes(file).forEach(prefix -> read(type, prefix, endpoints)));
                }
            } catch (IOException | RuntimeException e) {
                log.warn("Failed to read Symfony routes: {} - {}", file, e.toString());
            }
        }
        imports.routes().forEach(route ->
            add("routes", join("", route.path()), route.methods().isEmpty() ? List.of(DEFAULT_METHOD) : route.methods(), route.name(), endpoints));
        log.info("Found {} Symfony API endpoints", endpoints.size());
        return buildSuccessResult(List.of(), List.of(), endpoints.stream().distinct().toList(), List.of(), List.of(), List.of(), List.of());
    }

    private static void read(PhpClass type, String prefix, List<ApiEndpoint> endpoints) {
        List<Annotation> above = routes(type.annotations());
        Optional<Annotation> shared = above.stream().findFirst();
        List<String> bases = shared.map(SymfonyApiScanner::paths).orElse(List.of(""));
        List<Member> methods = type.members().stream().filter(Member::isMethod).toList();
        for (Member method : methods) {
            for (Annotation route : routes(method.annotations())) {
                List<String> allowed = methods(route).or(() -> shared.flatMap(SymfonyApiScanner::methods)).orElse(List.of(DEFAULT_METHOD));
                String description = route.text("name").orElse(type.name() + "::" + method.name());
                bases.forEach(base -> paths(route).forEach(path ->
                    add(type.name(), join(join(prefix, base), path), allowed, description, endpoints)));
            }
        }
        // The route of a class with one action stands above the class
        if (methods.stream().anyMatch(method -> method.name().equals("__invoke") && routes(method.annotations()).isEmpty())) {
            above.forEach(route -> paths(route).forEach(path -> add(type.name(), join(prefix, path),
                methods(route).orElse(List.of(DEFAULT_METHOD)), route.text("name").orElse(type.name()), endpoints)));
        }
    }

    private static List<Annotation> routes(List<Annotation> annotations) {
        return annotations.stream().filter(annotation -> annotation.name().equals(ROUTE)).toList();
    }

    /** Returns the path of a route, or one for each language. */
    private static List<String> paths(Annotation route) {
        List<String> paths = route.first("path").map(PhpClasses::texts).orElse(List.of());
        return paths.isEmpty() ? List.of("") : paths;
    }

    private static Optional<List<String>> methods(Annotation route) {
        return route.named("methods").map(PhpClasses::texts).filter(methods -> !methods.isEmpty())
            .map(methods -> methods.stream().flatMap(method -> Stream.of(method.split("\\|"))).map(String::toUpperCase).toList());
    }

    private static void add(String component, String path, List<String> methods, String description, List<ApiEndpoint> endpoints) {
        List<String> parameters = PARAMETER.matcher(path).results().map(match -> match.group(1)).toList();
        String schema = parameters.isEmpty() ? null : "Path: " + String.join(", ", parameters);
        methods.forEach(method -> endpoints.add(new ApiEndpoint(component, ApiType.REST, path, method, description, schema, null, null)));
    }

    /** Joins two parts of a path with one slash, and leaves out the slash at the end. */
    private static String join(String start, String end) {
        String path = ("/" + start + "/" + end).replaceAll("/{2,}", "/");
        return path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
    }
}
