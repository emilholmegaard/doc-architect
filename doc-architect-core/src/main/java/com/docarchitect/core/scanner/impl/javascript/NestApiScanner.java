package com.docarchitect.core.scanner.impl.javascript;

import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractSourceScanner;
import com.docarchitect.core.scanner.base.RouteGroups;
import com.docarchitect.core.scanner.base.SourceText;
import com.docarchitect.core.util.Technologies;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Finds the endpoints of NestJS controllers, with the path of the controller and the global prefix of the application.
 */
public class NestApiScanner extends AbstractSourceScanner {

    private static final Pattern CONTROLLER = Pattern.compile("@Controller\\s*\\(");
    private static final Pattern CLASS = Pattern.compile("\\bclass\\s+(\\w+)");
    private static final Pattern ROUTE = Pattern.compile("@(Get|Post|Put|Delete|Patch|Head|Options|All|Sse)\\s*\\(");
    private static final Pattern HANDLER = Pattern.compile("^\\s*(?:(?:public|private|protected|async|static)\\s+)*(\\w+)\\s*[(<]");
    private static final Pattern DECORATOR = Pattern.compile("\\G\\s*@[\\w.]+\\s*(\\()?");
    private static final Pattern PREFIX = Pattern.compile("\\.setGlobalPrefix\\s*(\\()");
    private static final Pattern VERSIONING = Pattern.compile("\\.enableVersioning\\s*(\\()");
    private static final Pattern VERSION = Pattern.compile("@Version\\s*(\\()");
    private static final Pattern MEMBER = Pattern.compile("^(\\w+)\\s*:\\s*(.*)$", Pattern.DOTALL);
    private static final Pattern CONSTANT = Pattern.compile("\\bconst\\s+([A-Z][A-Z0-9_]+)\\s*(?::\\s*\\w+\\s*)?=\\s*(\"[^\"\\n]*\"|'[^'\\n]*'|`[^`$\\n]*`)");
    /** A setting with a default in a zod schema, such as {@code BASE_PATH: z.string().default("/live")}. */
    private static final Pattern DEFAULT = Pattern.compile("\\b([A-Z][A-Z0-9_]+)\\s*:\\s*z\\.[^,\\n]*\\.default\\(\\s*(\"[^\"\\n]*\"|'[^'\\n]*')");
    /** Express applications can register classes with the same decorators in a router. */
    private static final Pattern REGISTERED = Pattern.compile("\\bregisterControllers?\\s*\\(\\s*([\\w.]+)\\s*,");
    private static final Pattern REFERENCE = Pattern.compile("\\$\\{(?:\\w+\\.)*(\\w+)}");
    private static final String NEUTRAL = "VERSION_NEUTRAL";

    /** The versions are null if neither the method nor the controller has any. */
    private record Route(String directory, String component, String method, String path, List<String> versions, String handler) {
    }

    /** What the start of an application says about all its routes. */
    private static final class Application {
        private String prefix = "";
        private List<String> excluded = List.of();
        private boolean hasVersions;
        private String versionPrefix = "v";
        private List<String> defaultVersions = List.of();
    }

    private final Map<String, Application> applications = new HashMap<>();
    /** Texts by name. A name can have several values in different files. */
    private final Map<String, Set<String>> constants = new HashMap<>();
    private final List<Route> routes = new ArrayList<>();

    @Override
    public String getId() {
        return "nestjs-api";
    }

    @Override
    public String getDisplayName() {
        return "NestJS API Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.JAVASCRIPT, Technologies.TYPESCRIPT);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.ts", "**/*.js");
    }

    @Override
    protected String technology() {
        return "NestJS";
    }

    @Override
    public ScanResult scan(ScanContext context) {
        applications.clear();
        constants.clear();
        routes.clear();
        return super.scan(context);
    }

    @Override
    protected boolean isRelevant(String content) {
        return content.contains("@Controller") || content.contains("setGlobalPrefix") || content.contains("enableVersioning")
            || content.contains("registerController") || CONSTANT.matcher(content).find() || DEFAULT.matcher(content).find();
    }

    @Override
    protected void read(String path, String content, Findings findings) {
        String directory = path.contains("/") ? path.substring(0, path.lastIndexOf('/') + 1) : "";
        String text = SourceText.withoutComments(content);
        Stream.concat(CONSTANT.matcher(text).results(), DEFAULT.matcher(text).results()).forEach(constant -> SourceText.literal(constant.group(2)).ifPresent(value ->
            constants.computeIfAbsent(constant.group(1), key -> new HashSet<>()).add(value)));
        readApplication(directory, text);
        Matcher controller = CONTROLLER.matcher(text);
        while (controller.find()) {
            Matcher type = CLASS.matcher(text);
            if (!type.find(controller.end())) {
                return;
            }
            int body = text.indexOf('{', type.end());
            int end = body < 0 ? text.length() : SourceText.blockEnd(text, body + 1);
            List<String> settings = SourceText.arguments(text, controller.end() - 1);
            List<String> bases = paths(settings);
            List<String> versions = settings.isEmpty() ? null : member(settings.getFirst(), "version").map(NestApiScanner::values).orElse(null);
            Matcher route = ROUTE.matcher(text).region(Math.max(body, type.end()), end);
            while (route.find()) {
                String method = switch (route.group(1)) {
                    case "All" -> RouteGroups.ANY;
                    case "Sse" -> "GET";
                    default -> route.group(1).toUpperCase(Locale.ROOT);
                };
                String handler = type.group(1) + "." + handler(text, route.start());
                List<String> own = version(text, route.start()).orElse(versions);
                for (String base : bases) {
                    for (String last : paths(SourceText.arguments(text, route.end() - 1))) {
                        routes.add(new Route(directory, type.group(1), method, RouteGroups.join(base, last.equals("/") ? "" : last), own, handler));
                    }
                }
            }
        }
    }

    /** The prefix for all controllers is in the file that starts the application, in a directory above them. */
    private void readApplication(String directory, String text) {
        Matcher prefix = PREFIX.matcher(text);
        if (prefix.find()) {
            List<String> arguments = SourceText.arguments(text, prefix.start(1));
            Application application = applications.computeIfAbsent(directory, key -> new Application());
            application.prefix = arguments.isEmpty() ? "" : values(arguments.getFirst()).stream().findFirst().orElse("");
            application.excluded = arguments.size() < 2 ? List.of() : member(arguments.get(1), "exclude")
                .map(list -> SourceText.arguments(list, 0).stream().map(item -> member(item, "path").orElse(item))
                    .flatMap(item -> values(item).stream()).toList()).orElse(List.of());
        }
        Matcher registered = REGISTERED.matcher(text);
        if (registered.find()) {
            Matcher router = Pattern.compile("\\.use\\s*\\(\\s*([^,()]+?)\\s*,\\s*" + Pattern.quote(registered.group(1)) + "\\s*\\)").matcher(text);
            if (router.find()) {
                applications.computeIfAbsent(directory, key -> new Application()).prefix =
                    values(router.group(1)).stream().findFirst().orElse("");
            }
        }
        Matcher versioning = VERSIONING.matcher(text);
        if (versioning.find()) {
            String options = SourceText.arguments(text, versioning.start(1)).stream().findFirst().orElse("{}");
            Application application = applications.computeIfAbsent(directory, key -> new Application());
            // Versions can also be in a header, and then they aren't in the path
            application.hasVersions = member(options, "type").map(type -> type.endsWith("URI")).orElse(true);
            application.defaultVersions = member(options, "defaultVersion").map(NestApiScanner::values).orElse(List.of());
            member(options, "prefix").ifPresent(value -> application.versionPrefix = SourceText.literal(value).orElse(""));
        }
    }

    @Override
    protected void finish(Findings findings) {
        routes.forEach(route -> {
            Application application = applications.entrySet().stream().filter(entry -> route.directory().startsWith(entry.getKey()))
                .max(Comparator.comparingInt(entry -> entry.getKey().length())).map(Map.Entry::getValue).orElseGet(Application::new);
            String path = resolved(route.path()).replaceAll("/{2,}", "/");
            String prefix = application.excluded.stream().anyMatch(excluded -> matches(resolved(excluded), path)) ? "" : resolved(application.prefix);
            List<String> versions = route.versions() == null ? application.defaultVersions : route.versions();
            for (String version : !application.hasVersions || versions.isEmpty() ? List.of(NEUTRAL) : versions) {
                String number = version.contains(NEUTRAL) ? "" : application.versionPrefix + resolved(version);
                findings.endpoint(route.component(), route.method(), RouteGroups.join(RouteGroups.join(prefix, number), path), route.handler());
            }
        });
    }

    private String resolved(String text) {
        return REFERENCE.matcher(text).replaceAll(match -> {
            Set<String> values = constants.getOrDefault(match.group(1), Set.of());
            return Matcher.quoteReplacement(values.size() == 1 ? values.iterator().next() : "{" + match.group(1) + "}");
        });
    }

    /** Checks if a path is one of those that {@code exclude} means, such as <code>health</code> or <code>files{/*rest}</code>. */
    private static boolean matches(String excluded, String path) {
        StringBuilder pattern = new StringBuilder();
        Matcher part = Pattern.compile("\\{/\\*\\w*}|\\(\\.\\*\\)|\\*\\w*|:\\w+|[^{(*:]+|.").matcher(excluded.replaceFirst("^/", ""));
        while (part.find()) {
            String text = part.group();
            pattern.append(text.startsWith("{/") ? "(?:/.*)?" : text.startsWith("(.") || text.startsWith("*") ? ".*"
                : text.startsWith(":") ? "[^/]+" : Pattern.quote(text));
        }
        return path.replaceFirst("^/", "").matches(pattern.toString());
    }

    /** Returns the versions in the decorators of a method, which can stand before or after the one with the route. */
    private static Optional<List<String>> version(String text, int route) {
        int start = Math.max(text.lastIndexOf('}', route), text.lastIndexOf(';', route)) + 1;
        Matcher version = VERSION.matcher(text);
        Matcher decorator = DECORATOR.matcher(text);
        int end = route;
        while (decorator.find(end)) {
            int close = decorator.group(1) == null ? decorator.end() - 1 : SourceText.closing(text, decorator.end() - 1);
            if (close < end) {
                break;
            }
            end = close + 1;
        }
        return version.region(start, end).find()
            ? SourceText.arguments(text, version.start(1)).stream().findFirst().map(NestApiScanner::values) : Optional.empty();
    }

    private static Optional<String> member(String object, String name) {
        return !object.startsWith("{") ? Optional.empty() : SourceText.arguments(object, 0).stream().map(MEMBER::matcher)
            .filter(member -> member.matches() && member.group(1).equals(name)).map(member -> member.group(2).strip()).findFirst();
    }

    /** Returns the texts of an expression or list. The name of a constant becomes <code>${NAME}</code>. */
    private static List<String> values(String expression) {
        List<String> items = expression.startsWith("[") ? SourceText.arguments(expression, 0) : List.of(expression);
        return items.stream().flatMap(item -> SourceText.literal(item)
            .or(() -> item.matches("(?:\\w+\\.)*[A-Z][A-Z0-9_]+") ? Optional.of("${" + item + "}") : Optional.empty()).stream()).toList();
    }

    private static List<String> paths(List<String> arguments) {
        if (arguments.isEmpty()) {
            return List.of("");
        }
        String argument = arguments.getFirst();
        if (argument.startsWith("{")) {
            argument = member(argument, "path").orElse("");
        }
        List<String> paths = values(argument);
        return paths.isEmpty() ? List.of("") : paths;
    }

    /** Skips the decorators before a method. */
    private static String handler(String text, int start) {
        int position = start;
        Matcher decorator = DECORATOR.matcher(text);
        while (decorator.find(position)) {
            int close = decorator.group(1) == null ? decorator.end() - 1 : SourceText.closing(text, decorator.end() - 1);
            if (close < position) {
                break;
            }
            position = close + 1;
        }
        Matcher handler = HANDLER.matcher(text).region(position, text.length());
        return handler.find() ? handler.group(1) : "?";
    }
}
