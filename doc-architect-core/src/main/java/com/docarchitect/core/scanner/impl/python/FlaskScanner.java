package com.docarchitect.core.scanner.impl.python;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
import com.docarchitect.core.scanner.base.SourceText;
import com.docarchitect.core.util.Technologies;

/**
 * Scanner for Flask REST endpoints in Python source files.
 *
 * <p>Uses regex patterns to extract Flask route decorators and function definitions.
 * Flask routes are typically module-level functions, which are not captured by AST parsers
 * that focus on class definitions.
 *
 * <p><b>Supported Decorator Styles</b></p>
 *
 * <p><b>Legacy Style (Flask 1.x):</b></p>
 * <ul>
 *   <li>{@code @app.route("/path", methods=["GET"])}</li>
 *   <li>{@code @app.route("/path", methods=["POST", "PUT"])}</li>
 *   <li>{@code @blueprint.route("/path", methods=["DELETE"])}</li>
 * </ul>
 *
 * <p><b>Modern Style (Flask 2.0+):</b></p>
 * <ul>
 *   <li>{@code @app.get("/path")}</li>
 *   <li>{@code @app.post("/path")}</li>
 *   <li>{@code @app.put("/path")}</li>
 *   <li>{@code @app.delete("/path")}</li>
 *   <li>{@code @app.patch("/path")}</li>
 *   <li>{@code @blueprint.get("/path")}</li>
 * </ul>
 *
 * <p><b>Parameter Extraction</b></p>
 * <ul>
 *   <li>Path parameters: {@code <user_id>} or {@code <int:user_id>}</li>
 *   <li>Query parameters: {@code request.args.get('param')}</li>
 *   <li>Body parameters: {@code request.json} or {@code request.get_json()}</li>
 * </ul>
 *
 * @see ApiEndpoint
 * @since 1.0.0
 */
public class FlaskScanner extends AbstractRegexScanner {

    // Scanner identification
    private static final String SCANNER_ID = "flask-rest";
    private static final String SCANNER_DISPLAY_NAME = "Flask REST Scanner";
    private static final int SCANNER_PRIORITY = 51;

    // File patterns
    private static final String PYTHON_FILE_PATTERN = "**/*.py";
    private static final String PYTHON_FILE_EXTENSION = ".py";

    // HTTP Methods
    private static final String HTTP_METHOD_GET = "GET";

    // Parsing constants
    private static final String DEFAULT_RESPONSE_SCHEMA = "dict";

    // Regex group indices for path parameters
    private static final int PATH_PARAM_TYPE_GROUP = 1;
    private static final int PATH_PARAM_NAME_GROUP = 2;

    /** A route: {@code @app.get("/users")} or {@code @users.route("/", methods=["GET", "POST"])}. */
    private static final Pattern DECORATOR = Pattern.compile("^@(\\w+)\\.(route|get|post|put|delete|patch)\\s*(\\()");
    private static final Pattern FUNCTION = Pattern.compile("^(?:async\\s+)?def\\s+(\\w+)\\s*(\\()");
    private static final Pattern METHODS = Pattern.compile("^methods\\s*=\\s*(.+)", Pattern.DOTALL);
    private static final Pattern RULE = Pattern.compile("^(?:rule\\s*=\\s*)?([rb]?['\"][^'\"]*['\"])$");
    private static final Pattern WORD = Pattern.compile("['\"](\\w+)['\"]");

    /**
     * Regex to extract path parameters: <user_id> or <int:user_id>.
     * Captures: (1) type (optional), (2) parameter name.
     */
    private static final Pattern PATH_PARAM_PATTERN = Pattern.compile(
        "<(?:(\\w+):)?(\\w+)>"
    );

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
        return Set.of(Technologies.PYTHON);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of(PYTHON_FILE_PATTERN);
    }

    @Override
    public int getPriority() {
        return SCANNER_PRIORITY;
    }

    @Override
    public ScannerApplicabilityStrategy getApplicabilityStrategy() {
        return ApplicabilityStrategies.hasPythonFiles()
            .and(ApplicabilityStrategies.hasFlask()
                .or(ApplicabilityStrategies.hasFileContaining("from flask", "import Flask", "@app.route", "@app.get")));
    }

    @Override
    public ScanResult scan(ScanContext context) {
        log.info("Scanning Flask endpoints in: {}", context.rootPath());

        List<ApiEndpoint> apiEndpoints = new ArrayList<>();
        List<Path> pythonFiles = context.findFiles(PYTHON_FILE_PATTERN).toList();

        if (pythonFiles.isEmpty()) {
            return emptyResult();
        }

        PythonRouters routers = PythonRouters.read(context.rootPath(), pythonFiles);
        for (Path pythonFile : pythonFiles) {
            try {
                parsePythonFile(pythonFile, PythonRouters.moduleName(context.rootPath(), pythonFile), routers, apiEndpoints);
            } catch (Exception e) {
                log.warn("Failed to parse Python file: {} - {}", pythonFile, e.getMessage());
            }
        }

        log.info("Found {} Flask endpoints", apiEndpoints.size());

        return buildSuccessResult(
            List.of(),
            List.of(),
            apiEndpoints,
            List.of(),
            List.of(),
            List.of(),
            List.of()
        );
    }

    private void parsePythonFile(
        Path file, String module, PythonRouters routers, List<ApiEndpoint> apiEndpoints
    ) throws IOException {
        String content = readFileContent(file);
        if (content.contains("fastapi") && !content.toLowerCase(Locale.ROOT).contains("flask")) {
            return; // FastAPI has the same decorators
        }
        String componentId = extractModuleName(file);
        List<String> decorators = new ArrayList<>();
        for (String statement : PythonClasses.statements(content)) {
            Matcher function = FUNCTION.matcher(statement);
            if (statement.startsWith("@")) {
                decorators.add(statement);
            } else {
                if (function.find()) {
                    String parameters = String.join(", ", SourceText.arguments(statement, function.start(2)));
                    for (String decorator : decorators) {
                        addEndpoints(decorator, module, routers, componentId, function.group(1), parameters, apiEndpoints);
                    }
                }
                decorators.clear();
            }
        }
    }

    private void addEndpoints(
        String decorator, String module, PythonRouters routers, String componentId, String function, String parameters,
        List<ApiEndpoint> apiEndpoints
    ) {
        Matcher route = DECORATOR.matcher(decorator);
        if (!route.find()) {
            return;
        }
        List<String> arguments = SourceText.arguments(decorator, route.start(3));
        String rule = arguments.stream().map(RULE::matcher).filter(Matcher::matches).findFirst()
            .flatMap(match -> SourceText.literal(match.group(1).replaceFirst("^[rb]", ""))).orElse(null);
        if (rule == null) {
            return;
        }
        List<String> methods = route.group(2).equals("route")
            ? arguments.stream().map(METHODS::matcher).filter(Matcher::find).findFirst()
                .map(match -> WORD.matcher(match.group(1)).results().map(word -> word.group(1).toUpperCase(Locale.ROOT)).toList())
                .filter(list -> !list.isEmpty()).orElse(List.of(HTTP_METHOD_GET))
            : List.of(route.group(2).toUpperCase(Locale.ROOT));
        for (String prefix : routers.prefixes(module, route.group(1))) {
            String path = (prefix + rule).isEmpty() ? "/" : prefix + rule;
            String requestSchema = buildRequestSchema(extractPathParameters(path), parameters);
            for (String method : methods) {
                apiEndpoints.add(new ApiEndpoint(componentId, ApiType.REST, path, method, componentId + "." + function,
                    requestSchema, DEFAULT_RESPONSE_SCHEMA, null));
                log.debug("Found Flask endpoint: {} {} -> {}", method, path, function);
            }
        }
    }

    /**
     * Extracts path parameters from the URL path.
     * Example: /users/<int:user_id>/items/<item_id> → [user_id: int, item_id]
     */
    private List<String> extractPathParameters(String path) {
        List<String> params = new ArrayList<>();
        Matcher matcher = PATH_PARAM_PATTERN.matcher(path);
        while (matcher.find()) {
            String type = matcher.group(PATH_PARAM_TYPE_GROUP);
            String name = matcher.group(PATH_PARAM_NAME_GROUP);
            if (type != null) {
                params.add(name + ": " + type);
            } else {
                params.add(name);
            }
        }
        return params;
    }

    /**
     * Builds request schema from extracted parameters.
     */
    private String buildRequestSchema(List<String> pathParams, String functionParams) {
        List<String> allParams = new ArrayList<>();

        if (!pathParams.isEmpty()) {
            allParams.add("Path: " + String.join(", ", pathParams));
        }

        // Check for request.args (query params) or request.json (body) in function params
        if (functionParams.contains("request")) {
            allParams.add("Body/Query: request object");
        }

        return allParams.isEmpty() ? null : String.join("; ", allParams);
    }

    /**
     * Extracts module name from file path.
     */
    private String extractModuleName(Path file) {
        String fileName = file.getFileName().toString();
        return fileName.replaceAll("\\" + PYTHON_FILE_EXTENSION + "$", "");
    }
}
