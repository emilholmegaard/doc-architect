package com.docarchitect.core.scanner.impl.elixir;

import com.docarchitect.core.scanner.base.AbstractSourceScanner;
import com.docarchitect.core.scanner.base.RouteGroups;
import com.docarchitect.core.util.Technologies;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the routes of Phoenix applications, with the paths of the scopes around them.
 */
public class PhoenixApiScanner extends AbstractSourceScanner {

    private static final Pattern MODULE = Pattern.compile("\\bdefmodule\\s+([\\w.]+)");
    private static final Pattern SCOPE = Pattern.compile("^scope\\b(?:[\\s(]+(?:path:\\s*)?\"([^\"]*)\")?");
    private static final Pattern RESOURCES = Pattern.compile("^(resources|resource)[\\s(]+\"([^\"]*)\"\\s*,\\s*([\\w.]+)");
    private static final Pattern ROUTE = Pattern.compile("^(get|post|put|delete|patch|head|options|live|forward|match)[\\s(]+(?::\\*\\s*,\\s*)?\"([^\"]*)\"\\s*,\\s*([\\w.]+)?");
    private static final Pattern ACTIONS = Pattern.compile("\\b(only|except):\\s*(?:\\[([^\\]]*)]|~w\\(([^)]*)\\)a)");
    private static final Pattern OPENS = Pattern.compile("\\bdo\\s*$|\\bfn\\b(?!.*\\bend\\b)");
    private static final Map<String, String> RESOURCE_ACTIONS = new LinkedHashMap<>();

    static {
        RESOURCE_ACTIONS.put("index", "GET ");
        RESOURCE_ACTIONS.put("edit", "GET /:id/edit");
        RESOURCE_ACTIONS.put("new", "GET /new");
        RESOURCE_ACTIONS.put("show", "GET /:id");
        RESOURCE_ACTIONS.put("create", "POST ");
        RESOURCE_ACTIONS.put("update", "PATCH /:id");
        RESOURCE_ACTIONS.put("delete", "DELETE /:id");
    }

    @Override
    public String getId() {
        return "phoenix-api";
    }

    @Override
    public String getDisplayName() {
        return "Phoenix API Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.ELIXIR);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.ex");
    }

    @Override
    protected String technology() {
        return "Phoenix";
    }

    @Override
    protected boolean isRelevant(String content) {
        return content.contains("Phoenix.Router") || content.contains(", :router") || content.contains("Plug.Router");
    }

    @Override
    protected void read(String path, String content, Findings findings) {
        Matcher module = MODULE.matcher(content);
        String component = module.find() ? module.group(1) : path;
        Deque<String> prefixes = new ArrayDeque<>();
        prefixes.push("");
        String pending = null;
        String[] lines = content.split("\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].replaceAll("(^|\\s)#.*$", "").trim();
            if (line.matches("end\\b.*")) {
                if (prefixes.size() > 1) {
                    prefixes.pop();
                }
                continue;
            }
            Matcher scope = SCOPE.matcher(line);
            Matcher resources = RESOURCES.matcher(line);
            Matcher route = ROUTE.matcher(line);
            if (scope.find()) {
                pending = RouteGroups.join(prefixes.peek(), scope.group(1) == null ? "" : scope.group(1));
            } else if (resources.find()) {
                // The options can be on the next line
                String options = line.endsWith(",") && i + 1 < lines.length ? line + lines[i + 1] : line;
                String start = RouteGroups.join(prefixes.peek(), resources.group(2));
                addResources(component, start, resources, options, findings);
                pending = resources.group(1).equals("resources") ? start + "/:id" : start;
            } else if (route.find()) {
                String method = switch (route.group(1)) {
                    case "live" -> "GET";
                    case "forward", "match" -> RouteGroups.ANY;
                    default -> route.group(1).toUpperCase(Locale.ROOT);
                };
                findings.endpoint(component, method, RouteGroups.join(prefixes.peek(), route.group(2)), route.group(3));
            }
            if (OPENS.matcher(line).find()) {
                prefixes.push(pending != null ? pending : prefixes.peek());
                pending = null;
            }
        }
    }

    private static void addResources(String component, String path, Matcher resources, String options, Findings findings) {
        Matcher actions = ACTIONS.matcher(options);
        boolean isLimited = actions.find();
        String list = isLimited ? actions.group(2) != null ? actions.group(2) : actions.group(3) : "";
        boolean isSingle = resources.group(1).equals("resource") || options.contains("singleton: true");
        RESOURCE_ACTIONS.forEach((action, route) -> {
            boolean isListed = Pattern.compile("\\b" + action + "\\b").matcher(list).find();
            if (isLimited && isListed != actions.group(1).equals("only") || isSingle && action.equals("index")) {
                return;
            }
            String[] parts = route.split(" ", 2);
            findings.endpoint(component, parts[0], path + (isSingle ? parts[1].replace("/:id", "") : parts[1]),
                resources.group(3) + "." + action);
        });
    }
}
