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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the endpoints of NestJS controllers, with the path of the controller and the global prefix of the application.
 */
public class NestApiScanner extends AbstractSourceScanner {

    private static final Pattern CONTROLLER = Pattern.compile("@Controller\\s*\\(");
    private static final Pattern CLASS = Pattern.compile("\\bclass\\s+(\\w+)");
    private static final Pattern ROUTE = Pattern.compile("@(Get|Post|Put|Delete|Patch|Head|Options|All|Sse)\\s*\\(");
    private static final Pattern HANDLER = Pattern.compile("^\\s*(?:(?:public|private|protected|async|static)\\s+)*(\\w+)\\s*[(<]");
    private static final Pattern DECORATOR = Pattern.compile("\\G\\s*@[\\w.]+\\s*(\\()?");
    private static final Pattern PATH = Pattern.compile("\\bpath\\s*:\\s*(\\[[^\\]]*]|[\"'`][^\"'`]*[\"'`])");
    private static final Pattern PREFIX = Pattern.compile("setGlobalPrefix\\s*\\(\\s*[\"'`]([^\"'`]+)");

    private record Route(String directory, String component, String method, String path, String handler) {
    }

    private final Map<String, String> prefixes = new HashMap<>();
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
        prefixes.clear();
        routes.clear();
        return super.scan(context);
    }

    @Override
    protected boolean isRelevant(String content) {
        return content.contains("@Controller") || content.contains("setGlobalPrefix");
    }

    @Override
    protected void read(String path, String content, Findings findings) {
        String directory = path.contains("/") ? path.substring(0, path.lastIndexOf('/') + 1) : "";
        String text = SourceText.withoutComments(content);
        Matcher prefix = PREFIX.matcher(text);
        if (prefix.find()) {
            prefixes.put(directory, prefix.group(1));
        }
        Matcher controller = CONTROLLER.matcher(text);
        while (controller.find()) {
            Matcher type = CLASS.matcher(text);
            if (!type.find(controller.end())) {
                return;
            }
            int body = text.indexOf('{', type.end());
            int end = body < 0 ? text.length() : SourceText.blockEnd(text, body + 1);
            List<String> bases = paths(SourceText.arguments(text, controller.end() - 1));
            Matcher route = ROUTE.matcher(text).region(Math.max(body, type.end()), end);
            while (route.find()) {
                String method = switch (route.group(1)) {
                    case "All" -> RouteGroups.ANY;
                    case "Sse" -> "GET";
                    default -> route.group(1).toUpperCase(Locale.ROOT);
                };
                String handler = type.group(1) + "." + handler(text, route.start());
                for (String base : bases) {
                    for (String last : paths(SourceText.arguments(text, route.end() - 1))) {
                        routes.add(new Route(directory, type.group(1), method, RouteGroups.join(base, last.equals("/") ? "" : last), handler));
                    }
                }
            }
        }
    }

    /** The prefix for all controllers is in the file that starts the application, in a directory above them. */
    @Override
    protected void finish(Findings findings) {
        routes.forEach(route -> {
            String prefix = prefixes.entrySet().stream().filter(entry -> route.directory().startsWith(entry.getKey()))
                .max(Comparator.comparingInt(entry -> entry.getKey().length())).map(Map.Entry::getValue).orElse("");
            findings.endpoint(route.component(), route.method(), RouteGroups.join(prefix, route.path()), route.handler());
        });
    }

    private static List<String> paths(List<String> arguments) {
        if (arguments.isEmpty()) {
            return List.of("");
        }
        String argument = arguments.getFirst();
        if (argument.startsWith("{")) {
            Matcher path = PATH.matcher(argument);
            argument = path.find() ? path.group(1) : "";
        }
        List<String> items = argument.startsWith("[") ? SourceText.arguments(argument, 0) : List.of(argument);
        List<String> paths = items.stream().flatMap(item -> SourceText.literal(item).stream()).toList();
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
