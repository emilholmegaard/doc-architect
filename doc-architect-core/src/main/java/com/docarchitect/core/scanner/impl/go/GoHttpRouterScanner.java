package com.docarchitect.core.scanner.impl.go;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.ApiType;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractRegexScanner;
import com.docarchitect.core.scanner.base.RouteGroups;
import com.docarchitect.core.scanner.base.SourceText;
import com.docarchitect.core.util.Technologies;

/**
 * Scanner for Go HTTP router endpoints across multiple frameworks.
 *
 * <p>This scanner parses Go source files using regex patterns to extract REST API endpoint
 * information from popular Go HTTP frameworks: Gin, Echo, Chi, Gorilla Mux, Fiber, and net/http.
 *
 * <p><b>Parsing Strategy:</b>
 * <ol>
 *   <li>Locate Go source files (*.go) using pattern matching</li>
 *   <li>Pre-filter files based on framework import detection</li>
 *   <li>Extract HTTP routes from framework-specific registration patterns</li>
 *   <li>Handle route groups and prefix concatenation</li>
 *   <li>Create ApiEndpoint records for each discovered endpoint</li>
 * </ol>
 *
 * <p><b>Supported Frameworks:</b>
 * <ul>
 *   <li><b>Gin:</b> {@code r.GET("/users/:id", handler)}</li>
 *   <li><b>Echo:</b> {@code e.GET("/users/:id", handler)}</li>
 *   <li><b>Chi:</b> {@code r.Get("/users/{id}", handler)}</li>
 *   <li><b>Gorilla Mux:</b> {@code r.HandleFunc("/users/{id}", handler).Methods("GET")}</li>
 *   <li><b>Fiber:</b> {@code app.Get("/users/:id", handler)}</li>
 *   <li><b>net/http:</b> {@code http.HandleFunc("/users", handler)}</li>
 * </ul>
 *
 * <p><b>Route Group Support:</b>
 * <pre>{@code
 * // Gin
 * v1 := r.Group("/api/v1")
 * v1.GET("/users", getUsers) // Detected as GET /api/v1/users
 *
 * // Chi
 * r.Route("/api", func(r chi.Router) {
 *     r.Get("/users", getUsers) // Detected as GET /api/users
 * })
 * }</pre>
 *
 * <p><b>Pre-filtering Strategy:</b>
 * Files are scanned only if they contain imports for supported frameworks:
 * <ul>
 *   <li>github.com/gin-gonic/gin</li>
 *   <li>github.com/labstack/echo</li>
 *   <li>github.com/go-chi/chi</li>
 *   <li>github.com/gorilla/mux</li>
 *   <li>github.com/gofiber/fiber</li>
 *   <li>net/http (stdlib)</li>
 * </ul>
 *
 * <p><b>Where the path of a route comes from:</b> groups can be in groups, in a field that another file uses
 * (common with Gorilla Mux), or in a parameter of a function that adds routes. {@link RouteGroups} combines them.
 * Frameworks with the same calls, such as Gitea's router, are found by the type of the variable.
 *
 * <p><b>Usage Example:</b>
 * <pre>{@code
 * Scanner scanner = new GoHttpRouterScanner();
 * ScanContext context = new ScanContext(
 *     projectRoot,
 *     "my-project",
 *     new HashSet<>(scanner.getSupportedFilePatterns())
 * );
 * ScanResult result = scanner.scan(context);
 * List<ApiEndpoint> endpoints = result.apiEndpoints();
 * }</pre>
 *
 * @see AbstractRegexScanner
 * @see ApiEndpoint
 * @since 1.0.0
 */
public class GoHttpRouterScanner extends AbstractRegexScanner {
    private static final String SCANNER_ID = "go-http-router";
    private static final String SCANNER_DISPLAY_NAME = "Go HTTP Router Scanner";
    private static final String GO_FILE_GLOB = "**/*.go";
    private static final Set<String> GO_FILE_PATTERNS = Set.of(GO_FILE_GLOB);
    private static final int PRIORITY = 50;

    // Framework import patterns
    private static final String GIN_IMPORT = "github.com/gin-gonic/gin";
    private static final String ECHO_IMPORT = "github.com/labstack/echo";
    private static final String CHI_IMPORT = "github.com/go-chi/chi";
    private static final String MUX_IMPORT = "github.com/gorilla/mux";
    private static final String FIBER_IMPORT = "github.com/gofiber/fiber";
    private static final String NET_HTTP_IMPORT = "net/http";

    private static final List<String> FRAMEWORK_IMPORTS =
        List.of(GIN_IMPORT, ECHO_IMPORT, CHI_IMPORT, MUX_IMPORT, FIBER_IMPORT);

    private static final String NAME = "([A-Za-z_]\\w*(?:\\.\\w+)*)";

    /** Types of variables that routes are added to, for example {@code *gin.RouterGroup} or {@code chi.Router}. */
    private static final String ROUTER_TYPE = "\\*?(?:\\w+\\.)?\\w*(?:Router|RouterGroup|Mux|Engine|Echo|Group|App)";

    private static final Pattern PACKAGE = Pattern.compile("^package\\s+(\\w+)", Pattern.MULTILINE);

    /** {@code v1 := r.Group("/v1")} and {@code users = api.PathPrefix("/users").Subrouter()}. */
    private static final Pattern ASSIGNMENT = Pattern.compile("(?<![\\w.])" + NAME + "\\s*:?=\\s*" + NAME + "\\.(?=\\w+\\()");
    private static final Pattern GROUP_CALL = Pattern.compile("^Group\\(");
    private static final Pattern SUBROUTER = Pattern.compile("^[^\\n;]*\\.Subrouter\\(\\)");
    private static final Pattern PATH_PREFIX = Pattern.compile("PathPrefix\\(");

    /** {@code r.Route("/users", func(r chi.Router) { ... })}. */
    private static final Pattern BLOCK_GROUP = Pattern.compile("\\.(?:Group|Route)\\(");
    private static final Pattern BLOCK_FUNCTION = Pattern.compile("func\\s*\\(\\s*(\\w*)[^)]*\\)\\s*\\{");

    private static final Pattern FUNCTION = Pattern.compile("\\bfunc\\s+(?:\\([^)]*\\)\\s*)?(\\w+)(\\()");
    private static final Pattern ROUTER_PARAMETER = Pattern.compile("(\\w+)\\s+" + ROUTER_TYPE);
    private static final Pattern CALL = Pattern.compile("(?<!func )\\b(\\w+)\\(");

    /** {@code r.GET("/users", list)}, {@code r.Get("/users", list)}. */
    private static final Pattern VERB_ROUTE = Pattern.compile(
        "\\.(GET|POST|PUT|DELETE|PATCH|HEAD|OPTIONS|Get|Post|Put|Delete|Patch|Head|Options|Any|All)\\(");

    /** {@code r.HandleFunc("/users", list).Methods("GET")}, {@code mux.Handle("GET /users", list)}. */
    private static final Pattern HANDLE_ROUTE = Pattern.compile("\\.(?:Handle|HandleFunc)\\(");

    /** {@code r.Method("GET", "/users", list)}. */
    private static final Pattern METHOD_ROUTE = Pattern.compile("\\.(?:Method|Methods|MethodFunc)\\(");

    /** {@code r.Combo("/users").Get(list).Post(create)}. */
    private static final Pattern COMBO_ROUTE = Pattern.compile("\\.Combo\\(");

    private static final Pattern CHAINED_CALL = Pattern.compile("\\s*\\.\\s*(\\w+)\\(");
    private static final Pattern HTTP_METHOD = Pattern.compile("http\\.Method(\\w+)|\"([A-Z]+(?:\\s*,\\s*[A-Z]+)*)\"");
    private static final Pattern METHOD_AND_PATH = Pattern.compile("(GET|POST|PUT|DELETE|PATCH|HEAD|OPTIONS)\\s+(/.*)");
    private static final Pattern WRAPPED_HANDLER = Pattern.compile("^[\\w.\\[\\]*]+(?=\\()");
    private static final Pattern PATH_CONSTANT = Pattern.compile("\\b(\\w+)\\s*(?:string\\s*)?:?=\\s*\"(/[^\"\\n]*)\"");

    /** A constant with the value of another constant. */
    private static final Pattern CONSTANT_ALIAS = Pattern.compile("^\\s*(?:const\\s+)?(\\w+)\\s*=\\s*(\\w+)\\s*$", Pattern.MULTILINE);

    /** {@code r.Mount("/api/v1", apiv1.Routes())}. */
    private static final Pattern MOUNT = Pattern.compile("\\.Mount\\(");
    private static final Pattern MOUNTED_FUNCTION = Pattern.compile("^(?:(\\w+)\\.)?(\\w+)\\(.*", Pattern.DOTALL);

    private static final String ANY_METHOD = "ANY";
    private static final String DEFAULT_METHOD = "GET";
    private static final Set<String> VERBS = Set.of("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS");

    /** A Go file with what is known about its route groups. */
    private record GoFile(Path path, String text, String componentId, RouteGroups groups) {
    }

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
        return Set.of(Technologies.GO, Technologies.GOLANG);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return GO_FILE_PATTERNS;
    }

    @Override
    public int getPriority() {
        return PRIORITY;
    }

    @Override
    public boolean appliesTo(ScanContext context) {
        return hasAnyFiles(context, GO_FILE_PATTERNS.toArray(new String[0]));
    }

    /**
     * Pre-filter files to only scan those containing HTTP framework imports.
     *
     * <p>This avoids scanning Go files that don't contain HTTP routing code,
     * reducing unnecessary processing and improving performance.
     *
     * @param file path to Go source file
     * @return true if file contains HTTP framework imports, false otherwise
     */
    protected boolean shouldScanFile(Path file) {
        try {
            String content = readFileContent(file);

            boolean hasFrameworkImport = FRAMEWORK_IMPORTS.stream().anyMatch(content::contains)
                || content.contains(NET_HTTP_IMPORT) && HANDLE_ROUTE.matcher(content).find()
                || ROUTER_PARAMETER.matcher(content).find() && VERB_ROUTE.matcher(content).find();

            if (hasFrameworkImport) {
                log.debug("Including file with HTTP framework imports: {}", file.getFileName());
            }

            return hasFrameworkImport;
        } catch (IOException e) {
            log.debug("Failed to read file for pre-filtering: {}", file);
            return false;
        }
    }

    @Override
    public ScanResult scan(ScanContext context) {
        log.info("Scanning Go HTTP routes in: {}", context.rootPath());

        List<ApiEndpoint> apiEndpoints = new ArrayList<>();
        Set<Path> goFiles = new LinkedHashSet<>();

        GO_FILE_PATTERNS.forEach(pattern -> context.findFiles(pattern)
            .filter(file -> !GoFiles.isForTests(context, file)).forEach(goFiles::add));

        if (goFiles.isEmpty()) {
            log.warn("No Go files found in project");
            return emptyResult();
        }

        int skippedFiles = 0;
        List<GoFile> files = new ArrayList<>();
        Map<String, String> constants = new HashMap<>();
        Map<String, String> aliases = new HashMap<>();
        for (Path goFile : goFiles) {
            try {
                String content = readFileContent(goFile);
                PATH_CONSTANT.matcher(content).results()
                    .forEach(match -> constants.putIfAbsent(match.group(1), match.group(2)));
                CONSTANT_ALIAS.matcher(content).results()
                    .forEach(match -> aliases.putIfAbsent(match.group(1), match.group(2)));
                // Pre-filter files before attempting to parse
                if (!shouldScanFile(goFile)) {
                    skippedFiles++;
                    continue;
                }
                files.add(new GoFile(goFile, SourceText.withoutComments(content), extractComponentId(goFile, content),
                    new RouteGroups()));
            } catch (IOException e) {
                log.error("Failed to read Go file: {}", goFile, e);
                // Continue processing other files instead of failing completely
            }
        }

        aliases.forEach((name, other) -> {
            if (constants.containsKey(other)) {
                constants.putIfAbsent(name, constants.get(other));
            }
        });
        files.forEach(file -> readGroups(file, constants));
        shareFields(files);
        files.forEach(file -> addMounts(file, files, constants));
        // A function that adds routes can call another one
        addFunctionPrefixes(files, constants);
        addFunctionPrefixes(files, constants);
        files.forEach(file -> apiEndpoints.addAll(readRoutes(file, constants)));

        log.debug("Pre-filtered {} files (no HTTP framework imports)", skippedFiles);
        log.info("Found {} HTTP endpoints across {} Go files (parsed {}/{})",
            apiEndpoints.size(), goFiles.size(), files.size(), goFiles.size());

        return buildSuccessResult(
            List.of(), // No components
            List.of(), // No dependencies
            apiEndpoints,
            List.of(), // No message flows
            List.of(), // No data entities
            List.of(), // No relationships
            List.of()  // No warnings
        );
    }

    /**
     * Extracts component ID from package name in Go file.
     *
     * @param goFile path to Go file
     * @param content file content
     * @return component ID (package name)
     */
    private String extractComponentId(Path goFile, String content) {
        // Extract package name from Go file
        Matcher matcher = PACKAGE.matcher(content);

        if (matcher.find()) {
            return matcher.group(1);
        }

        // Fallback to parent directory name
        return goFile.getParent().getFileName().toString();
    }

    private static void readGroups(GoFile file, Map<String, String> constants) {
        String text = file.text();
        Matcher assignment = ASSIGNMENT.matcher(text);
        while (assignment.find()) {
            String call = text.substring(assignment.end(), Math.min(text.length(), assignment.end() + 400));
            Optional<String> path = Optional.empty();
            Matcher subrouter = SUBROUTER.matcher(call);
            if (GROUP_CALL.matcher(call).find()) {
                path = firstArgument(text, text.indexOf('(', assignment.end()), constants);
            } else if (subrouter.find()) {
                Matcher prefix = PATH_PREFIX.matcher(subrouter.group());
                path = prefix.find()
                    ? firstArgument(text, assignment.end() + prefix.end() - 1, constants) : Optional.of("");
            }
            String variable = assignment.group(1);
            // A field also has this path in other functions
            int end = variable.contains(".") ? text.length() : SourceText.blockEnd(text, assignment.end());
            path.ifPresent(value -> file.groups().add(
                variable, assignment.group(2), value, assignment.start(), assignment.start() + 1, end));
        }

        Matcher block = BLOCK_GROUP.matcher(text);
        while (block.find()) {
            List<String> arguments = SourceText.arguments(text, block.end() - 1);
            int close = SourceText.closing(text, block.end() - 1);
            Matcher function = BLOCK_FUNCTION.matcher(text);
            Optional<SourceText.Receiver> receiver = SourceText.receiver(text, block.start());
            boolean onlyFunction = arguments.size() == 1 && arguments.getFirst().startsWith("func");
            if (receiver.isEmpty() || arguments.stream().noneMatch(argument -> argument.startsWith("func"))
                || !function.region(block.end(), close).find()) {
                continue;
            }
            String variable = function.group(1).isEmpty() ? receiver.get().name() : function.group(1);
            String path = onlyFunction ? "" : value(arguments.getFirst(), constants).orElse("");
            file.groups().add(variable, receiver.get().name(), path, block.start(), function.end(), close);
        }
    }

    /** Fields such as {@code api.routes.users} get their path in one file and their routes in others. */
    private static void shareFields(List<GoFile> files) {
        Map<Path, Map<String, String>> fields = new HashMap<>();
        for (GoFile file : files) {
            Matcher assignment = ASSIGNMENT.matcher(file.text());
            while (assignment.find()) {
                String path = file.groups().prefix(assignment.group(1), file.text().length() - 1);
                if (assignment.group(1).contains(".") && !path.isEmpty()) {
                    fields.computeIfAbsent(file.path().getParent(), key -> new HashMap<>())
                        .putIfAbsent(assignment.group(1), path);
                }
            }
        }
        files.forEach(file -> fields.getOrDefault(file.path().getParent(), Map.of())
            .forEach((field, path) -> file.groups().add(field, null, path, 0, 0, file.text().length())));
    }

    /** Finds the path of routers that another function creates, for example {@code r.Mount("/admin", adminRouter())}. */
    private static void addMounts(GoFile file, List<GoFile> files, Map<String, String> constants) {
        findCalls(file, MOUNT, (call, receiver, arguments) -> {
            Optional<String> path = value(arguments.getFirst(), constants);
            Matcher mounted = MOUNTED_FUNCTION.matcher(arguments.getLast());
            if (path.isEmpty() || !mounted.matches()) {
                return;
            }
            String prefix = RouteGroups.join(file.groups().prefix(receiver.name(), call.start()), path.get());
            Path directory = mounted.group(1) == null ? file.path().getParent() : importedDirectory(file, mounted.group(1));
            for (GoFile other : files) {
                Matcher function = FUNCTION.matcher(other.text());
                while (other.path().getParent().endsWith(directory) && function.find()) {
                    int close = SourceText.closing(other.text(), function.start(2));
                    int body = close < 0 ? -1 : other.text().indexOf('{', close);
                    if (function.group(1).equals(mounted.group(2)) && body >= 0) {
                        other.groups().add(RouteGroups.ANY, null, prefix, body, body,
                            SourceText.blockEnd(other.text(), body + 1));
                    }
                }
            }
        });
    }

    /** Returns the last two directories of an imported package. */
    private static Path importedDirectory(GoFile file, String name) {
        Matcher matcher = Pattern.compile("(?:\\b" + name + "\\s+\"([^\"]+)\"|\"([^\"]*/" + name + ")\")").matcher(file.text());
        Path path = Path.of(!matcher.find() ? name : matcher.group(1) != null ? matcher.group(1) : matcher.group(2));
        return path.getNameCount() > 2 ? path.subpath(path.getNameCount() - 2, path.getNameCount()) : path.getFileName();
    }

    /** Finds the path of routers that are passed to a function, for example {@code addUserRoutes(v1)}. */
    private static void addFunctionPrefixes(List<GoFile> files, Map<String, String> constants) {
        Map<String, Map<Integer, String>> prefixes = new HashMap<>();
        for (GoFile file : files) {
            Matcher call = CALL.matcher(file.text());
            while (call.find()) {
                if (VERBS.contains(call.group(1).toUpperCase(Locale.ROOT)) || call.group(1).equals("func")) {
                    continue;
                }
                List<String> arguments = SourceText.arguments(file.text(), call.end() - 1);
                for (int i = 0; i < arguments.size(); i++) {
                    String prefix = routerPath(file, arguments.get(i), call.start(), constants);
                    if (!prefix.isEmpty()) {
                        prefixes.computeIfAbsent(call.group(1), key -> new HashMap<>()).putIfAbsent(i, prefix);
                    }
                }
            }
        }
        for (GoFile file : files) {
            Matcher function = FUNCTION.matcher(file.text());
            while (function.find()) {
                Map<Integer, String> known = prefixes.getOrDefault(function.group(1), Map.of());
                int close = known.isEmpty() ? -1 : SourceText.closing(file.text(), function.start(2));
                int body = close < 0 ? -1 : file.text().indexOf('{', close);
                if (body < 0) {
                    continue;
                }
                List<String> parameters = SourceText.arguments(file.text(), function.start(2));
                int end = SourceText.blockEnd(file.text(), body + 1);
                known.forEach((index, prefix) -> {
                    Matcher parameter = ROUTER_PARAMETER.matcher(index < parameters.size() ? parameters.get(index) : "");
                    if (parameter.matches()) {
                        file.groups().add(parameter.group(1), null, prefix, body, body, end);
                    }
                });
            }
        }
    }

    /** Returns the path of an argument such as {@code v1} or {@code router.Group("/v1")}; empty text if it has none. */
    private static String routerPath(GoFile file, String argument, int position, Map<String, String> constants) {
        int dot = argument.indexOf(".Group(");
        if (dot < 0) {
            return file.groups().prefix(argument, position);
        }
        String path = firstArgument(argument, dot + ".Group".length(), constants).orElse("");
        return RouteGroups.join(file.groups().prefix(argument.substring(0, dot), position), path);
    }

    private static List<ApiEndpoint> readRoutes(GoFile file, Map<String, String> constants) {
        List<ApiEndpoint> endpoints = new ArrayList<>();
        boolean usesFramework = FRAMEWORK_IMPORTS.stream().anyMatch(file.text()::contains);

        findCalls(file, VERB_ROUTE, (call, receiver, arguments) -> {
            String path = value(arguments.getFirst(), constants).orElse(null);
            boolean upperCase = VERBS.contains(call.group(1));
            // Other types also have a method Get with two arguments, but their first argument isn't a path
            if (arguments.size() > 1 && path != null && (upperCase || path.isEmpty() || path.startsWith("/"))
                && (usesFramework || isRouter(file, receiver))) {
                String method = call.group(1).toUpperCase(Locale.ROOT);
                endpoints.add(endpoint(file, receiver, call.start(), path,
                    VERBS.contains(method) ? method : ANY_METHOD, handler(file, arguments)));
            }
        });
        findCalls(file, HANDLE_ROUTE, (call, receiver, arguments) -> {
            List<String> methods = methods(arguments.getFirst());
            boolean methodFirst = !methods.isEmpty() && arguments.size() > 2;
            String path = value(arguments.get(methodFirst ? 1 : 0), constants).orElse(null);
            if (path == null || arguments.size() < 2) {
                return;
            }
            Matcher withMethod = METHOD_AND_PATH.matcher(path);
            if (withMethod.matches()) {
                methods = List.of(withMethod.group(1));
                path = withMethod.group(2);
            } else if (!methodFirst) {
                methods = chainedMethods(file.text(), call.end() - 1);
            }
            if (path.startsWith("/") || path.isEmpty() && !methods.isEmpty()) {
                for (String method : methods.isEmpty() ? List.of(DEFAULT_METHOD) : methods) {
                    endpoints.add(endpoint(file, receiver, call.start(), path, method, handler(file, arguments)));
                }
            }
        });
        findCalls(file, METHOD_ROUTE, (call, receiver, arguments) -> {
            String path = arguments.size() < 3 ? null : value(arguments.get(1), constants).orElse(null);
            if (path != null && (path.isEmpty() || path.startsWith("/"))) {
                methods(arguments.getFirst()).forEach(method -> endpoints.add(
                    endpoint(file, receiver, call.start(), path, method, handler(file, arguments))));
            }
        });
        findCalls(file, COMBO_ROUTE, (call, receiver, arguments) -> {
            String path = value(arguments.getFirst(), constants).orElse(null);
            if (path == null) {
                return;
            }
            Matcher chained = CHAINED_CALL.matcher(file.text());
            int position = SourceText.closing(file.text(), call.end() - 1) + 1;
            while (chained.region(position, file.text().length()).lookingAt()) {
                String method = chained.group(1).toUpperCase(Locale.ROOT);
                if (VERBS.contains(method)) {
                    endpoints.add(endpoint(file, receiver, call.start(), path, method,
                        handler(file, SourceText.arguments(file.text(), chained.end() - 1))));
                }
                int close = SourceText.closing(file.text(), chained.end() - 1);
                if (close < 0) {
                    break;
                }
                position = close + 1;
            }
        });
        return endpoints.stream().distinct().toList();
    }

    /** Handles one call that can be a route. */
    private interface RouteCall {
        void accept(Matcher call, SourceText.Receiver receiver, List<String> arguments);
    }

    private static void findCalls(GoFile file, Pattern pattern, RouteCall route) {
        Matcher call = pattern.matcher(file.text());
        while (call.find()) {
            List<String> arguments = SourceText.arguments(file.text(), call.end() - 1);
            Optional<SourceText.Receiver> receiver = SourceText.receiver(file.text(), call.start());
            if (!arguments.isEmpty() && receiver.isPresent()) {
                route.accept(call, receiver.get(), arguments);
            }
        }
    }

    private static boolean isRouter(GoFile file, SourceText.Receiver receiver) {
        return Pattern.compile("\\b" + Pattern.quote(receiver.name()) + "\\s+" + ROUTER_TYPE + "\\b").matcher(file.text()).find();
    }

    private static ApiEndpoint endpoint(
        GoFile file, SourceText.Receiver receiver, int position, String path, String method, String handler
    ) {
        String fullPath = RouteGroups.join(file.groups().prefix(receiver.name(), position), path);
        return new ApiEndpoint(file.componentId(), ApiType.REST, fullPath.isEmpty() ? "/" : fullPath, method, handler,
            null, null, null);
    }

    /** Returns the methods of {@code .Methods("GET", http.MethodHead)} after a route. */
    private static List<String> chainedMethods(String text, int open) {
        Matcher chained = CHAINED_CALL.matcher(text);
        int close = SourceText.closing(text, open);
        while (close >= 0 && chained.region(close + 1, text.length()).lookingAt()) {
            if (chained.group(1).equals("Methods")) {
                return SourceText.arguments(text, chained.end() - 1).stream().flatMap(a -> methods(a).stream()).toList();
            }
            close = SourceText.closing(text, chained.end() - 1);
        }
        return List.of();
    }

    private static List<String> methods(String expression) {
        Matcher matcher = HTTP_METHOD.matcher(expression.trim());
        if (!matcher.matches()) {
            return List.of();
        }
        String names = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
        return Arrays.stream(names.toUpperCase(Locale.ROOT).split("\\s*,\\s*")).filter(VERBS::contains).toList();
    }

    /** Returns the function that handles a route, without the functions around it that for example check a session. */
    private static String handler(GoFile file, List<String> arguments) {
        boolean handlerFirst = file.text().contains(ECHO_IMPORT) && arguments.size() > 1;
        String handler = arguments.isEmpty() ? "" : handlerFirst ? arguments.get(1) : arguments.getLast();
        Matcher wrapper = WRAPPED_HANDLER.matcher(handler);
        while (!handler.startsWith("func") && wrapper.find()) {
            List<String> inner = SourceText.arguments(handler, wrapper.end());
            if (inner.isEmpty() || SourceText.literal(inner.getFirst()).isPresent()) {
                return wrapper.group();
            }
            handler = inner.getFirst();
            wrapper = WRAPPED_HANDLER.matcher(handler);
        }
        return handler.startsWith("func") ? "func" : handler.lines().findFirst().orElse("");
    }

    private static Optional<String> firstArgument(String text, int open, Map<String, String> constants) {
        return SourceText.arguments(text, open).stream().findFirst().flatMap(path -> value(path, constants));
    }

    /** Returns the text of an expression such as {@code apiPath + "/users"}; empty if a part is unknown. */
    private static Optional<String> value(String expression, Map<String, String> constants) {
        Optional<String> literal = SourceText.literal(expression);
        if (literal.isPresent() || !expression.matches("[\\w.\"/{}:+\\s-]+")) {
            return literal;
        }
        StringBuilder value = new StringBuilder();
        for (String part : expression.split("\\+")) {
            String name = part.trim().substring(part.trim().lastIndexOf('.') + 1);
            Optional<String> text = SourceText.literal(part).or(() -> Optional.ofNullable(constants.get(name)));
            if (text.isEmpty()) {
                return Optional.empty();
            }
            value.append(text.get());
        }
        return Optional.of(value.toString());
    }
}
