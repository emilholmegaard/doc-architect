package com.docarchitect.core.scanner.impl.python;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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
import com.docarchitect.core.util.TypeExpression;

/**
 * Scanner for FastAPI REST endpoints in Python source files.
 *
 * <p>Since we're running in Java, we parse Python files as TEXT using regex patterns
 * to extract route decorators and function definitions.
 *
 * <p><b>Supported Patterns</b></p>
 * <ul>
 *   <li>{@code @app.get("/path")} - FastAPI instance endpoints</li>
 *   <li>{@code @router.get("/path")} - APIRouter endpoints</li>
 *   <li>{@code @api.get("/path")} - Custom variable names</li>
 *   <li>Supports any valid Python variable name: {@code @my_router.post("/items")}</li>
 *   <li>All HTTP methods: GET, POST, PUT, DELETE, PATCH</li>
 * </ul>
 *
 * <p><b>Parameter Extraction</b></p>
 * <ul>
 *   <li>Path parameters: {@code {user_id}} or {@code {item_id: int}}</li>
 *   <li>Query parameters: {@code param: Query(...)} or {@code param: Optional[str] = Query(None)}</li>
 *   <li>Body parameters: {@code body: Model} or {@code body: dict}</li>
 * </ul>
 *
 * <p><b>Regex Patterns</b></p>
 * <ul>
 *   <li>{@code DECORATOR_PATTERN}: {@code @[a-zA-Z_][a-zA-Z0-9_]*\.(get|post|put|delete|patch)\s*\(\s*['"](.*?)['"]}</li>
 *   <li>{@code FUNCTION_PATTERN}: {@code def\s+(\w+)\s*\((.*?)\):}</li>
 *   <li>{@code PATH_PARAM_PATTERN}: {@code \{(\w+)(?::\s*\w+)?\}}</li>
 *   <li>{@code QUERY_PARAM_PATTERN}: {@code (\w+):\s*.*?Query\(}</li>
 * </ul>
 *
 * <p>Other typed parameters are read from the request body, unless the type is simple or stands for a dependency. The
 * response type is {@code response_model} or the return type of the function.</p>
 *
 * @see ApiEndpoint
 * @since 1.0.0
 */
public class FastAPIScanner extends AbstractRegexScanner {

    private static final String SCANNER_ID = "fastapi-rest";
    private static final String SCANNER_DISPLAY_NAME = "FastAPI REST Scanner";
    private static final String PATTERN_PYTHON_FILES = "**/*.py";
    
    private static final String PYTHON_FILE_EXTENSION = "\\.py$";
    
    private static final String FUNCTION_PREFIX = "def ";
    private static final String ASYNC_FUNCTION_PREFIX = "async def ";

    private static final String PARAM_QUERY = "Query(";
    private static final String PARAM_PATH = "Path(";
    private static final String PARAM_HEADER = "Header(";

    private static final Pattern SCALAR_TYPE = Pattern.compile(
        "(?:int|str|float|bool|bytes|UUID|datetime|date|time|timedelta|Decimal|Literal|EmailStr)");
    private static final Pattern ROUTER_PREFIX = Pattern.compile(
        "(?m)^\\s*(\\w+)\\s*(?::\\s*\\w+\\s*)?=\\s*(?:\\w+\\.)?APIRouter\\((?:[^()]|\\([^()]*\\))*?\\bprefix\\s*=\\s*['\"]([^'\"]*)['\"]");
    private static final Pattern DEPENDENCY_ALIAS = Pattern.compile(
        "(?m)^(\\w+)\\s*(?::\\s*TypeAlias\\s*)?=\\s*Annotated\\[(?:[^\\[\\]]|\\[[^\\[\\]]*\\])*?\\b(?:Depends|Security)\\(");
    private static final Pattern DEPENDENCY = Pattern.compile("\\b(?:Depends|Security|Cookie|Form|File)\\(");
    private static final Set<String> FRAMEWORK_TYPES = Set.of(
        "Request", "Response", "WebSocket", "BackgroundTasks", "HTTPConnection", "SecurityScopes");

    private static final String SCHEMA_PATH_PREFIX = "Path: ";
    private static final String SCHEMA_QUERY_PREFIX = "Query: ";
    private static final String SCHEMA_BODY_PREFIX = "Body: ";
    private static final String SCHEMA_SEPARATOR = "; ";
    private static final String PARAM_SEPARATOR = ", ";
    private static final String TYPE_SEPARATOR = ": ";

    private static final int MAX_FUNCTION_SEARCH_LINES = 30;

    /**
     * Regex to match FastAPI decorator: @app.get("/users") or @router.post("/items") or @api.get("/v1").
     * Matches any valid Python identifier (variable name) before the HTTP method.
     * Captures: (1) variable name, (2) HTTP method, (3) path.
     */
    private static final Pattern DECORATOR_PATTERN = Pattern.compile(
        "@([a-zA-Z_][a-zA-Z0-9_]*)\\.(get|post|put|delete|patch)\\s*\\(\\s*['\"](.+?)['\"]"
    );

    /**
     * Regex to match function definition: def get_user(user_id: int): or async def get_user() -> Any:.
     * Captures: (1) function name, (2) parameters.
     * Handles both sync and async functions, and optional return type annotations.
     */
    private static final Pattern FUNCTION_PATTERN = Pattern.compile(
        "(?s)(?:async\\s+)?def\\s+(\\w+)\\s*\\((.*)\\)\\s*(?:->\\s*(.+?))?\\s*:$"
    );

    /**
     * Regex to extract path parameters: {user_id} or {item_id: int}.
     * Captures: (1) parameter name.
     */
    private static final Pattern PATH_PARAM_PATTERN = Pattern.compile(
        "\\{(\\w+)(?::\\s*\\w+)?\\}"
    );

    /**
     * Regex to match query parameters: param: Query(...) or param: Optional[str] = Query(None).
     * Captures: (1) parameter name.
     */
    private static final Pattern QUERY_PARAM_PATTERN = Pattern.compile(
        "(\\w+):\\s*.*?Query\\("
    );

    /**
     * Regex to match body parameters: body: UserModel or item: dict.
     * Captures: (1) parameter name, (2) type.
     */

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
        return Set.of(PATTERN_PYTHON_FILES);
    }

    @Override
    public int getPriority() {
        return 50;
    }

    @Override
    public ScannerApplicabilityStrategy getApplicabilityStrategy() {
        return ApplicabilityStrategies.hasPythonFiles()
            .and(ApplicabilityStrategies.hasFastAPI()
                .or(ApplicabilityStrategies.hasFileContaining("from fastapi", "import FastAPI", "@app.get", "@app.post")));
    }

    @Override
    public ScanResult scan(ScanContext context) {
        log.info("Scanning FastAPI endpoints in: {}", context.rootPath());

        List<ApiEndpoint> apiEndpoints = new ArrayList<>();
        List<Path> pythonFiles = context.findFiles(PATTERN_PYTHON_FILES).toList();

        if (pythonFiles.isEmpty()) {
            return emptyResult();
        }

        Set<String> dependencyAliases = dependencyAliases(pythonFiles);
        for (Path pythonFile : pythonFiles) {
            try {
                parsePythonFile(pythonFile, apiEndpoints, dependencyAliases);
            } catch (Exception e) {
                log.warn("Failed to parse Python file: {} - {}", pythonFile, e.getMessage());
            }
        }

        log.info("Found {} FastAPI endpoints", apiEndpoints.size());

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

    private void parsePythonFile(
        Path file, List<ApiEndpoint> apiEndpoints, Set<String> dependencyAliases
    ) throws IOException {
        List<String> lines = readFileLines(file);
        String componentId = extractModuleName(file);
        Map<String, String> prefixes = new HashMap<>();
        ROUTER_PREFIX.matcher(String.join("\n", lines)).results()
            .forEach(match -> prefixes.put(match.group(1), match.group(2)));

        for (int i = 0; i < lines.size(); i++) {
            String decoratorText = extractDecoratorText(lines, i);
            if (decoratorText == null) {
                continue;
            }

            Matcher decoratorMatcher = DECORATOR_PATTERN.matcher(decoratorText);
            if (decoratorMatcher.find()) {
                int functionStartIndex = findFunctionStartIndex(lines, i);
                ApiEndpoint endpoint = createEndpointFromDecorator(
                    decoratorMatcher,
                    lines,
                    functionStartIndex,
                    componentId,
                    decoratorText,
                    prefixes.getOrDefault(decoratorMatcher.group(1), ""),
                    dependencyAliases
                );

                if (endpoint != null) {
                    apiEndpoints.add(endpoint);
                    log.debug("Found FastAPI endpoint: {} {}", endpoint.method(), endpoint.path());
                }
            }
        }
    }

    /**
     * Extracts decorator text, handling both single-line and multi-line decorators.
     * Returns null if the line is not a FastAPI decorator.
     */
    private String extractDecoratorText(List<String> lines, int lineIndex) {
        String line = lines.get(lineIndex).trim();

        if (!line.startsWith("@")) {
            return null;
        }

        // Check if this looks like a FastAPI decorator
        if (!containsHttpMethod(line)) {
            return null;
        }

        return collectMultiLineDecorator(lines, lineIndex);
    }

    /**
     * Checks if line contains an HTTP method decorator.
     */
    private boolean containsHttpMethod(String line) {
        return line.contains(".get(") || line.contains(".post(") ||
               line.contains(".put(") || line.contains(".delete(") ||
               line.contains(".patch(");
    }

    /**
     * Collects a multi-line decorator into a single string.
     */
    private String collectMultiLineDecorator(List<String> lines, int startIndex) {
        StringBuilder decorator = new StringBuilder();
        int openParens = 0;
        boolean started = false;

        for (int i = startIndex; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            decorator.append(line).append(" ");

            // Count parentheses to find the end
            for (char c : line.toCharArray()) {
                if (c == '(') {
                    openParens++;
                    started = true;
                } else if (c == ')') {
                    openParens--;
                }
            }

            if (started && openParens == 0) {
                break;
            }
        }

        return decorator.toString();
    }

    /**
     * Finds the index where the function definition starts after a decorator.
     */
    private int findFunctionStartIndex(List<String> lines, int decoratorIndex) {
        // Skip past any additional decorator lines
        int index = decoratorIndex;
        while (index < lines.size()) {
            String line = lines.get(index).trim();
            // Check for both "def" and "async def"
            if (line.startsWith(FUNCTION_PREFIX) || line.startsWith(ASYNC_FUNCTION_PREFIX)) {
                return index;
            }
            index++;
            if (index - decoratorIndex > MAX_FUNCTION_SEARCH_LINES) {
                break;
            }
        }
        return decoratorIndex + 1;
    }

    /**
     * Creates an ApiEndpoint from a matched decorator and function definition.
     */
    private ApiEndpoint createEndpointFromDecorator(
            Matcher decoratorMatcher,
            List<String> lines,
            int functionStartIndex,
            String componentId,
            String decoratorText,
            String prefix,
            Set<String> dependencyAliases) {

        String httpMethod = decoratorMatcher.group(2).toUpperCase();
        String path = prefix + decoratorMatcher.group(3);

        String functionLine = findNextFunctionDefinition(lines, functionStartIndex);
        if (functionLine == null) {
            return null;
        }

        Matcher funcMatcher = FUNCTION_PATTERN.matcher(functionLine);
        if (!funcMatcher.find()) {
            return null;
        }

        String functionName = funcMatcher.group(1);
        String parameters = funcMatcher.group(2);

        List<String> pathParams = extractPathParameters(path);
        List<String> typedPathParams = pathParams.stream().map(name -> withType(name, parameters)).toList();
        List<String> queryParams = extractQueryParameters(parameters);
        List<String> bodyParams = extractBodyParameters(parameters, pathParams, dependencyAliases);

        String requestSchema = buildRequestSchema(typedPathParams, queryParams, bodyParams);

        return new ApiEndpoint(
            componentId,
            ApiType.REST,
            path,
            httpMethod,
            componentId + "." + functionName,
            requestSchema,
            responseType(decoratorText, funcMatcher.group(3)),
            null
        );
    }

    private static String withType(String name, String parameters) {
        return TypeExpression.split(parameters, ',').stream()
            .map(parameter -> TypeExpression.split(parameter, '=').getFirst())
            .filter(parameter -> parameter.matches("(?s)" + Pattern.quote(name) + "\\s*:.*"))
            .map(parameter -> name + TYPE_SEPARATOR + parameter.substring(parameter.indexOf(':') + 1).strip())
            .findFirst().orElse(name);
    }

    /**
     * Returns the type that FastAPI uses for the response: {@code response_model}, or else the function's return type,
     * or null if neither is known.
     */
    private static String responseType(String decoratorText, String returnType) {
        String arguments = decoratorText.substring(decoratorText.indexOf('(') + 1, decoratorText.lastIndexOf(')'));
        for (String argument : TypeExpression.split(arguments, ',')) {
            if (argument.matches("(?s)response_model\\s*=.*")) {
                return argument.substring(argument.indexOf('=') + 1).strip();
            }
        }
        return returnType == null || returnType.equals("Any") ? null : returnType;
    }

    /**
     * Returns the signature of the next function, up to the colon that ends it.
     *
     * @param lines all lines of the file
     * @param startIndex line to start from
     * @return signature on one line, or null if there is no function
     */
    private String findNextFunctionDefinition(List<String> lines, int startIndex) {
        int index = startIndex;
        while (index < lines.size() && !lines.get(index).strip().matches("(?:async\\s+)?def\\s.*")) {
            if (++index > startIndex + MAX_FUNCTION_SEARCH_LINES) {
                return null;
            }
        }
        StringBuilder signature = new StringBuilder();
        int depth = 0;
        for (; index < lines.size(); index++) {
            for (char character : lines.get(index).strip().replaceFirst("\\s#[^'\"]*$", "").toCharArray()) {
                signature.append(character);
                depth += "([{".indexOf(character) >= 0 ? 1 : ")]}".indexOf(character) >= 0 ? -1 : 0;
                if (character == ':' && depth == 0) {
                    return signature.toString();
                }
            }
            signature.append(' ');
        }
        return null;
    }

    /** Finds types that stand for a dependency, such as {@code SessionDep = Annotated[Session, Depends(get_db)]}. */
    private Set<String> dependencyAliases(List<Path> files) {
        Set<String> aliases = new HashSet<>();
        for (Path file : files) {
            try {
                DEPENDENCY_ALIAS.matcher(readFileContent(file)).results().forEach(match -> aliases.add(match.group(1)));
            } catch (IOException e) {
                log.warn("Could not read {}: {}", file, e.toString());
            }
        }
        return aliases;
    }

    /**
     * Extracts path parameters from the URL path.
     * Example: /users/{user_id}/items/{item_id} → [user_id, item_id]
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
     * Extracts query parameters from function parameters.
     * Example: user_id: int = Query(...) → [user_id]
     */
    private List<String> extractQueryParameters(String parameters) {
        List<String> params = new ArrayList<>();
        Matcher matcher = QUERY_PARAM_PATTERN.matcher(parameters);
        while (matcher.find()) {
            params.add(matcher.group(1));
        }
        return params;
    }

    /**
     * Extracts body parameters from function parameters.
     * Example: body: UserCreate, item: dict → [body: UserCreate, item: dict]
     */
    private List<String> extractBodyParameters(
        String parameters, List<String> pathParameters, Set<String> dependencyAliases
    ) {
        List<String> params = new ArrayList<>();
        for (String param : TypeExpression.split(parameters, ',')) {
            List<String> parts = TypeExpression.split(param, '=');
            int colon = parts.getFirst().indexOf(':');
            if (colon < 0) {
                continue;
            }
            String name = parts.getFirst().substring(0, colon).strip();
            String type = parts.getFirst().substring(colon + 1).strip();
            boolean isOtherSource = param.contains(PARAM_QUERY) || param.contains(PARAM_PATH) || param.contains(PARAM_HEADER)
                || DEPENDENCY.matcher(param).find();
            // FastAPI reads simple types from the path or the query
            TypeExpression parsed = TypeExpression.parse(type);
            boolean isSimple = !parsed.isCollection() && !parsed.isMap() && parsed.names()
                .allMatch(typeName -> SCALAR_TYPE.matcher(typeName).matches());
            if (!isOtherSource && !isSimple && !pathParameters.contains(name) && !FRAMEWORK_TYPES.contains(type)
                && !dependencyAliases.contains(type)) {
                params.add(name + TYPE_SEPARATOR + type);
            }
        }
        return params;
    }

    /**
     * Builds request schema from extracted parameters.
     */
    private String buildRequestSchema(List<String> pathParams, List<String> queryParams, List<String> bodyParams) {
        List<String> allParams = new ArrayList<>();

        if (!pathParams.isEmpty()) {
            allParams.add(SCHEMA_PATH_PREFIX + String.join(PARAM_SEPARATOR, pathParams));
        }
        if (!queryParams.isEmpty()) {
            allParams.add(SCHEMA_QUERY_PREFIX + String.join(PARAM_SEPARATOR, queryParams));
        }
        if (!bodyParams.isEmpty()) {
            allParams.add(SCHEMA_BODY_PREFIX + String.join(PARAM_SEPARATOR, bodyParams));
        }

        return allParams.isEmpty() ? null : String.join(SCHEMA_SEPARATOR, allParams);
    }

    /**
     * Extracts module name from file path.
     */
    private String extractModuleName(Path file) {
        String fileName = file.getFileName().toString();
        return fileName.replaceAll(PYTHON_FILE_EXTENSION, "");
    }
}
