package com.docarchitect.core.scanner.impl.php;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Stream;
import com.docarchitect.core.scanner.base.RouteGroups;
import com.docarchitect.core.scanner.base.SourceText;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.ApiType;
import com.docarchitect.core.scanner.ApplicabilityStrategies;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScannerApplicabilityStrategy;
import com.docarchitect.core.scanner.base.AbstractRegexScanner;
import com.docarchitect.core.util.Technologies;

/**
 * Scanner for Laravel REST endpoints in PHP source files.
 *
 * <p>Parses Laravel route definitions using regex patterns to extract API endpoints.
 * Supports both route files (routes/web.php, routes/api.php) and controller-based routing.
 *
 * <p><b>Supported Patterns</b></p>
 * <ul>
 *   <li>{@code Route::get('/users', [UserController::class, 'index'])} - Class-based routing</li>
 *   <li>{@code Route::post('/users', 'UserController@store')} - String-based routing</li>
 *   <li>{@code Route::resource('posts', PostController::class)} - Resource routes</li>
 *   <li>{@code Route::apiResource('comments', CommentController::class)} - API resource routes</li>
 *   <li>All HTTP methods: GET, POST, PUT, DELETE, PATCH, OPTIONS</li>
 * </ul>
 *
 * <p><b>Path Parameter Extraction</b></p>
 * <ul>
 *   <li>Required parameters: {@code {id}}, {@code {user}}</li>
 *   <li>Optional parameters: {@code {id?}}</li>
 *   <li>Constrained parameters: {@code {id}} with where clause</li>
 * </ul>
 *
 * <p><b>Route Groups</b></p>
 * <p>Groups can be in groups, and a file can load the routes of another file with a path before them:</p>
 * <ul>
 *   <li>{@code Route::prefix('api/v1')->group(...)}</li>
 *   <li>{@code Route::group(['prefix' => 'admin'], ...)}</li>
 *   <li>{@code Route::prefix('api')->group(base_path('routes/api.php'))}</li>
 *   <li>{@code ->withRouting(api: __DIR__.'/../routes/api.php')}, which adds "api"</li>
 * </ul>
 *
 * @see ApiEndpoint
 * @since 1.0.0
 */
public class LaravelApiScanner extends AbstractRegexScanner {

    private static final String SCANNER_ID = "laravel-api";
    private static final String SCANNER_DISPLAY_NAME = "Laravel API Scanner";
    private static final String PATTERN_PHP_FILES = "**/*.php";
    private static final String PATTERN_ROUTES_ROOT = "routes/*.php";
    private static final String PATTERN_ROUTES_NESTED = "**/routes/*.php";

    private static final int SCANNER_PRIORITY = 50;

    private static final Pattern ROUTE = Pattern.compile("(?<!\\w)Route::(?=\\w)");
    private static final Set<String> VERBS = Set.of("get", "post", "put", "patch", "delete", "options");
    private static final Set<String> KNOWN_METHODS = Set.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS");
    private static final Pattern PREFIX_OPTION = Pattern.compile("['\"]prefix['\"]\\s*=>\\s*['\"]([^'\"]*)['\"]");
    private static final Pattern OTHER_FILE = Pattern.compile(
        "(?:\\brequire(?:_once)?|\\binclude(?:_once)?)\\s*\\(?\\s*([^;]*?['\"][^'\"]+\\.php['\"])");
    private static final Pattern ROUTING = Pattern.compile("->\\s*withRouting\\s*(\\()");
    private static final Pattern NAMED_ARGUMENT = Pattern.compile("^(\\w+)\\s*:(?!:)\\s*(.*)$", Pattern.DOTALL);
    private static final Pattern TEXT = Pattern.compile("['\"]([^'\"]*)['\"]");
    private static final Pattern RESOURCE_KEY = Pattern.compile("['\"]([^'\"]+)['\"]\\s*=>");
    private static final Pattern PHP_PATH = Pattern.compile("['\"]([^'\"]+\\.php)['\"]");

    /** The file that loads another route file, and the path that it gives to all routes in it. */
    private record Place(Path file, String prefix) {
    }

    /**
     * Regex to match controller action from route definition.
     * Matches: [UserController::class, 'index'] or 'UserController@index'
     * Captures: (1) controller name, (2) action name
     */
    private static final Pattern CONTROLLER_ACTION_PATTERN = Pattern.compile(
        "(?:\\[\\s*([A-Za-z0-9_\\\\]+)::class\\s*,\\s*['\"]([^'\"]+)['\"]\\])|" +
        "(?:['\"]([A-Za-z0-9_\\\\]+)@([^'\"]+)['\"])"
    );

    /**
     * Regex to extract path parameters from Laravel routes.
     * Matches: {id}, {user?}, {post}
     * Captures: (1) parameter name (without optional marker)
     */
    private static final Pattern PATH_PARAM_PATTERN = Pattern.compile(
        "\\{([a-zA-Z_][a-zA-Z0-9_]*)\\??\\}"
    );

    private static final String PHP_FILE_EXTENSION = "\\.php$";
    private static final String SCHEMA_PATH_PREFIX = "Path: ";

    @Override
    public String getId() {
        return SCANNER_ID;
    }

    @Override
    public String getDisplayName() {
        return SCANNER_DISPLAY_NAME;
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.PHP);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of(PATTERN_PHP_FILES, PATTERN_ROUTES_ROOT, PATTERN_ROUTES_NESTED);
    }

    @Override
    public int getPriority() {
        return SCANNER_PRIORITY;
    }

    @Override
    public ScannerApplicabilityStrategy getApplicabilityStrategy() {
        return ApplicabilityStrategies.hasFiles("**/*.php")
            .and(ApplicabilityStrategies.hasDependency("laravel")
                .or(ApplicabilityStrategies.hasFileContaining(
                    "use Illuminate\\Support\\Facades\\Route",
                    "Route::get",
                    "Route::post",
                    "Route::resource"
                )));
    }

    @Override
    public ScanResult scan(ScanContext context) {
        log.info("Scanning Laravel API endpoints in: {}", context.rootPath());

        List<ApiEndpoint> apiEndpoints = new ArrayList<>();

        // First, scan route files specifically (both root and nested patterns)
        Set<Path> routeFiles = new LinkedHashSet<>();
        context.findFiles(PATTERN_ROUTES_ROOT).forEach(routeFiles::add);
        context.findFiles(PATTERN_ROUTES_NESTED).forEach(routeFiles::add);

        Map<Path, Place> places = new HashMap<>();
        context.findFiles(PATTERN_PHP_FILES).forEach(file -> {
            try {
                findPlaces(file, places);
            } catch (Exception e) {
                log.debug("Failed to read {}: {}", file, e.getMessage());
            }
        });

        for (Path routeFile : routeFiles) {
            try {
                parseRouteFile(routeFile, places, apiEndpoints);
            } catch (Exception e) {
                log.warn("Failed to parse Laravel route file: {} - {}", routeFile, e.getMessage());
            }
        }

        // Then scan PHP files for inline route definitions (less common but possible)
        List<Path> phpFiles = context.findFiles(PATTERN_PHP_FILES)
            .filter(f -> !isRouteFile(f))
            .toList();

        for (Path phpFile : phpFiles) {
            try {
                if (shouldScanFile(phpFile)) {
                    parseRouteFile(phpFile, places, apiEndpoints);
                }
            } catch (Exception e) {
                log.debug("Failed to parse PHP file for routes: {} - {}", phpFile, e.getMessage());
            }
        }

        log.info("Found {} Laravel API endpoints", apiEndpoints.size());

        return buildSuccessResult(
            List.of(),           // No components
            List.of(),           // No dependencies
            apiEndpoints,        // API endpoints
            List.of(),           // No message flows
            List.of(),           // No data entities
            List.of(),           // No relationships
            List.of()            // No warnings
        );
    }

    /**
     * Checks if a file is a Laravel route file.
     */
    private boolean isRouteFile(Path file) {
        String pathStr = file.toString().replace('\\', '/');
        return pathStr.contains("/routes/");
    }

    /**
     * Pre-filters files to only scan those likely to contain route definitions.
     */
    private boolean shouldScanFile(Path file) throws IOException {
        String content = readFileContent(file);
        return content.contains("Route::") || content.contains("Illuminate\\Support\\Facades\\Route");
    }

    /**
     * Finds the files that a file loads routes from: {@code Route::prefix('api')->group(base_path('routes/api.php'))}.
     */
    private void findPlaces(Path file, Map<Path, Place> places) throws IOException {
        String source = readFileContent(file);
        if (!source.contains("Route::") && !source.contains("withRouting")) {
            return;
        }
        String content = PhpArray.withoutComments(source);
        RouteGroups groups = readGroups(content);
        routes(content).forEach((position, calls) -> calls.call("group").ifPresent(group -> {
            String last = group.arguments().isEmpty() ? "" : group.arguments().getLast();
            if (!last.contains("{")) {
                otherFile(file, last).ifPresent(other ->
                    places.putIfAbsent(other, new Place(file, groups.prefix(RouteGroups.ANY, group.open() + 1))));
            }
        }));
        Matcher required = OTHER_FILE.matcher(content);
        while (required.find()) {
            String prefix = groups.prefix(RouteGroups.ANY, required.start());
            otherFile(file, required.group(1)).filter(other -> !prefix.isEmpty() || isRouteFile(file))
                .ifPresent(other -> places.putIfAbsent(other, new Place(file, prefix)));
        }
        Matcher routing = ROUTING.matcher(content);
        if (routing.find()) {
            Map<String, String> arguments = new HashMap<>();
            SourceText.arguments(content, routing.start(1)).stream().map(NAMED_ARGUMENT::matcher).filter(Matcher::find)
                .forEach(argument -> arguments.put(argument.group(1), argument.group(2)));
            String prefix = SourceText.literal(arguments.getOrDefault("apiPrefix", "'api'")).orElse("api");
            otherFile(file, arguments.getOrDefault("api", "")).ifPresent(other ->
                places.putIfAbsent(other, new Place(file, prefix)));
        }
    }

    /** Finds a file by an expression such as {@code __DIR__.'/auth.php'} or {@code base_path('routes/api.php')}. */
    private static Optional<Path> otherFile(Path file, String expression) {
        Matcher path = PHP_PATH.matcher(expression);
        if (!path.find()) {
            return Optional.empty();
        }
        String relative = path.group(1).replaceFirst("^/+", "");
        if (expression.contains("__DIR__")) {
            return Optional.of(file.resolveSibling(relative).normalize()).filter(Files::isRegularFile);
        }
        return Stream.iterate(file.getParent(), Objects::nonNull, Path::getParent).limit(8)
            .map(directory -> directory.resolve(relative).normalize()).filter(Files::isRegularFile).findFirst();
    }

    private static String prefix(Path file, Map<Path, Place> places, Set<Path> visited) {
        Place place = places.get(file.normalize());
        return place == null || !visited.add(file) ? ""
            : RouteGroups.join(prefix(place.file(), places, visited), place.prefix());
    }

    private static Map<Integer, PhpCalls> routes(String content) {
        Map<Integer, PhpCalls> routes = new TreeMap<>();
        ROUTE.matcher(content).results().forEach(route -> routes.put(route.start(), PhpCalls.read(content, route.end())));
        return routes;
    }

    /** Returns the path that a route or a group gets from the calls next to it. */
    private static String ownPrefix(PhpCalls calls) {
        String prefix = "";
        for (PhpCalls.Call call : calls.calls()) {
            if (call.name().equals("prefix")) {
                prefix = RouteGroups.join(prefix, call.text(0).orElse(""));
            } else if (call.name().equals("group") && !call.arguments().isEmpty()) {
                Matcher option = PREFIX_OPTION.matcher(call.arguments().getFirst());
                if (call.arguments().size() > 1 && option.find()) {
                    prefix = RouteGroups.join(prefix, option.group(1));
                }
            }
        }
        return prefix;
    }

    private static RouteGroups readGroups(String content) {
        RouteGroups groups = new RouteGroups();
        routes(content).forEach((position, calls) -> calls.call("group").ifPresent(group ->
            groups.add(RouteGroups.ANY, RouteGroups.ANY, ownPrefix(calls), position, group.open() + 1, group.close())));
        return groups;
    }

    /**
     * Parses a PHP file for Laravel route definitions.
     */
    private void parseRouteFile(Path file, Map<Path, Place> places, List<ApiEndpoint> apiEndpoints) throws IOException {
        String content = PhpArray.withoutComments(readFileContent(file));
        String componentId = extractComponentId(file);
        RouteGroups groups = readGroups(content);
        String filePrefix = prefix(file, places, new HashSet<>());

        routes(content).forEach((position, calls) -> {
            if (calls.call("group").isPresent()) {
                return;
            }
            String prefix = RouteGroups.join(RouteGroups.join(filePrefix, groups.prefix(RouteGroups.ANY, position)), ownPrefix(calls));
            for (PhpCalls.Call call : calls.calls()) {
                String name = call.name().toLowerCase(Locale.ROOT);
                if (VERBS.contains(name) || name.equals("any")) {
                    call.text(0).ifPresent(path ->
                        addRoute(componentId, name.toUpperCase(Locale.ROOT), prefix, path, call, content, apiEndpoints));
                    return;
                } else if (name.equals("match")) {
                    call.text(1).ifPresent(path -> TEXT.matcher(call.arguments().getFirst()).results()
                        .map(method -> method.group(1).toUpperCase(Locale.ROOT)).filter(KNOWN_METHODS::contains)
                        .forEach(method -> addRoute(componentId, method, prefix, path, call, content, apiEndpoints)));
                    return;
                } else if (name.matches("(?:api)?resource")) {
                    call.text(0).ifPresent(resource -> addResource(componentId, prefix, resource, name.startsWith("api"), calls, apiEndpoints));
                    return;
                } else if (name.matches("(?:api)?resources") && !call.arguments().isEmpty()) {
                    RESOURCE_KEY.matcher(call.arguments().getFirst()).results().forEach(resource ->
                        addResource(componentId, prefix, resource.group(1), name.startsWith("api"), calls, apiEndpoints));
                    return;
                }
            }
        });
    }

    private void addRoute(
        String componentId, String method, String prefix, String path, PhpCalls.Call call, String content, List<ApiEndpoint> apiEndpoints
    ) {
        String fullPath = absolute(RouteGroups.join(prefix, path));
        List<String> parameters = extractPathParameters(fullPath);
        apiEndpoints.add(new ApiEndpoint(componentId, ApiType.REST, fullPath, method,
            controllerAction(content.substring(call.open(), call.close() + 1)),
            parameters.isEmpty() ? null : SCHEMA_PATH_PREFIX + String.join(", ", parameters), null, null));
        log.debug("Found Laravel route: {} {}", method, fullPath);
    }

    private static String absolute(String path) {
        return path.startsWith("/") ? path : "/" + path;
    }

    /** Adds the routes of a resource. In {@code photos.comments}, each part before the last has a parameter. */
    private void addResource(
        String componentId, String prefix, String resource, boolean isApiResource, PhpCalls calls, List<ApiEndpoint> apiEndpoints
    ) {
        String[] parts = resource.split("\\.");
        StringBuilder path = new StringBuilder(prefix);
        for (int i = 0; i < parts.length - 1; i++) {
            path.append('/').append(parts[i]).append("/{").append(parameter(parts[i])).append('}');
        }
        List<ApiEndpoint> all = new ArrayList<>();
        generateResourceEndpoints(absolute(RouteGroups.join(path.toString(), parts[parts.length - 1])),
            parts[parts.length - 1], componentId, isApiResource, all);
        Optional<List<String>> only = calls.call("only").map(PhpCalls.Call::texts);
        List<String> except = calls.call("except").map(PhpCalls.Call::texts).orElse(List.of());
        all.stream().filter(endpoint -> {
            String action = endpoint.description().substring(endpoint.description().lastIndexOf('.') + 1);
            return only.map(actions -> actions.contains(action)).orElse(true) && !except.contains(action);
        }).forEach(apiEndpoints::add);
    }

    private String parameter(String resource) {
        return getSingularForm(resource.substring(resource.lastIndexOf('/') + 1)).replace('-', '_');
    }

    /**
     * Generates standard REST endpoints for a Laravel resource.
     */
    private void generateResourceEndpoints(String basePath, String resourceName, String componentId,
                                           boolean isApiResource, List<ApiEndpoint> apiEndpoints) {
        String singularParam = "{" + parameter(resourceName) + "}";

        // Standard resource routes
        // index - GET /resources
        apiEndpoints.add(createResourceEndpoint(componentId, basePath, "GET", resourceName + ".index"));

        // store - POST /resources
        apiEndpoints.add(createResourceEndpoint(componentId, basePath, "POST", resourceName + ".store"));

        // show - GET /resources/{id}
        apiEndpoints.add(createResourceEndpoint(componentId, basePath + "/" + singularParam, "GET",
            resourceName + ".show", singularParam));

        // update - PUT/PATCH /resources/{id}
        apiEndpoints.add(createResourceEndpoint(componentId, basePath + "/" + singularParam, "PUT",
            resourceName + ".update", singularParam));

        // destroy - DELETE /resources/{id}
        apiEndpoints.add(createResourceEndpoint(componentId, basePath + "/" + singularParam, "DELETE",
            resourceName + ".destroy", singularParam));

        // Non-API resources also include create and edit views
        if (!isApiResource) {
            // create - GET /resources/create
            apiEndpoints.add(createResourceEndpoint(componentId, basePath + "/create", "GET",
                resourceName + ".create"));

            // edit - GET /resources/{id}/edit
            apiEndpoints.add(createResourceEndpoint(componentId, basePath + "/" + singularParam + "/edit", "GET",
                resourceName + ".edit", singularParam));
        }
    }

    /**
     * Creates an ApiEndpoint for a resource route.
     */
    private ApiEndpoint createResourceEndpoint(String componentId, String path, String method,
                                               String description) {
        return createResourceEndpoint(componentId, path, method, description, null);
    }

    /**
     * Creates an ApiEndpoint for a resource route with path parameter.
     */
    private ApiEndpoint createResourceEndpoint(String componentId, String path, String method,
                                               String description, String pathParam) {
        String requestSchema = pathParam != null ? SCHEMA_PATH_PREFIX + pathParam : null;

        return new ApiEndpoint(
            componentId,
            ApiType.REST,
            path,
            method,
            description,
            requestSchema,
            null,
            null
        );
    }

    /**
     * Attempts to get a singular form of a resource name.
     *
     * <p>Simple heuristic implementation for common English pluralization patterns:</p>
     * <ul>
     *   <li>words ending in "ies" → replace with "y" (e.g., "categories" → "category")</li>
     *   <li>words ending in "es" after s/x/z/ch/sh → remove "es" (e.g., "boxes" → "box")</li>
     *   <li>words ending in "s" → remove "s" (e.g., "articles" → "article")</li>
     * </ul>
     */
    private String getSingularForm(String plural) {
        if (plural.endsWith("ies") && plural.length() > 3) {
            return plural.substring(0, plural.length() - 3) + "y";
        } else if (plural.endsWith("ses") || plural.endsWith("xes") || plural.endsWith("zes") ||
                   plural.endsWith("ches") || plural.endsWith("shes")) {
            return plural.substring(0, plural.length() - 2);
        } else if (plural.endsWith("s") && plural.length() > 1) {
            return plural.substring(0, plural.length() - 1);
        }
        return plural;
    }

    private static String controllerAction(String arguments) {
        Matcher matcher = CONTROLLER_ACTION_PATTERN.matcher(arguments);
        if (!matcher.find()) {
            return null;
        }
        String controller = matcher.group(1) != null ? matcher.group(1) : matcher.group(3);
        String action = matcher.group(2) != null ? matcher.group(2) : matcher.group(4);
        return controller.substring(controller.lastIndexOf('\\') + 1) + "@" + action;
    }

    /**
     * Extracts path parameters from a route path.
     */
    private List<String> extractPathParameters(String path) {
        List<String> params = new ArrayList<>();
        Matcher matcher = PATH_PARAM_PATTERN.matcher(path);
        while (matcher.find()) {
            params.add(matcher.group(1));
        }
        return params;
    }

    /**
     * Extracts a component ID from the file path.
     */
    private String extractComponentId(Path file) {
        String fileName = file.getFileName().toString();
        return fileName.replaceAll(PHP_FILE_EXTENSION, "");
    }
}
