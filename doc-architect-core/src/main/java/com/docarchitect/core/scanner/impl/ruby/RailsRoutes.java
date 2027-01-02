package com.docarchitect.core.scanner.impl.ruby;

import com.docarchitect.core.scanner.base.RouteGroups;
import com.docarchitect.core.scanner.base.SourceText;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the language of {@code config/routes.rb}.
 */
final class RailsRoutes {

    /**
     * A route.
     *
     * @param method HTTP method
     * @param path path
     * @param action controller and action, such as {@code api/users#show}
     */
    record Route(String method, String path, String action) {
    }

    /** What a block means for the routes in it. */
    private enum Kind { SCOPE, RESOURCES, RESOURCE, MEMBER, COLLECTION }

    /**
     * The block around a statement.
     *
     * @param path path before the routes; for resources the one of the whole list
     * @param member path of one of the resources
     * @param nested path before the routes of resources in this one
     * @param module modules of the controllers, separated with slashes
     * @param controller controller of routes without one, or null
     * @param shallow path before the first resources with the option {@code shallow}, or null without it
     */
    private record Scope(Kind kind, String path, String member, String nested, String module, String controller, String shallow) {

        private static Scope plain(String path, String module, String controller, String shallow) {
            return new Scope(Kind.SCOPE, path, path, path, module, controller, shallow);
        }

        private Scope as(Kind other) {
            return new Scope(other, path, member, nested, module, controller, shallow);
        }

        /** Returns the path before a route without {@code on:}. */
        private String inside() {
            return switch (kind) {
                case RESOURCES -> nested;
                case MEMBER -> member;
                default -> path;
            };
        }
    }

    private record Statement(String text, List<Statement> children) {
    }

    private record Action(String name, String method, String end, boolean isOne) {
    }

    private static final List<Action> ACTIONS = List.of(new Action("index", "GET", "", false), new Action("new", "GET", "/new", false),
        new Action("create", "POST", "", false), new Action("show", "GET", "", true), new Action("edit", "GET", "/edit", true),
        new Action("update", "PATCH", "", true), new Action("update", "PUT", "", true), new Action("destroy", "DELETE", "", true));
    private static final Pattern KEYWORD = Pattern.compile("^(\\w+)\\b(?![.=])\\s*(\\(?)");
    private static final Pattern OPENS = Pattern.compile("^(?:if|unless|case|while|until|begin|def|class|module|for)\\b.*|.*(?:\\bdo|\\{)\\s*(?:\\|[^|]*\\|)?$");
    private static final Pattern CONTINUES = Pattern.compile(".*(?:,|\\\\|=>|&&|\\|\\|)$");
    private static final Pattern OPTION = Pattern.compile("^(?::?(\\w+)\\s*=>|(\\w+):(?!:))\\s*(.*)$", Pattern.DOTALL);
    private static final Pattern SHORT_ROUTE = Pattern.compile("^(['\"][^'\"]*['\"])\\s*=>\\s*(.*)$", Pattern.DOTALL);
    private static final Pattern WORD = Pattern.compile("[\\w/-]+");
    private static final Pattern ONLY_IN_TESTS = Pattern.compile("^if\\s+Rails\\.env\\.(?:test|development)\\?.*");
    private static final Pattern OPTIONAL = Pattern.compile("\\(([^()]*)\\)");
    private static final Set<String> VERBS = Set.of("get", "post", "put", "patch", "delete", "options");
    /** Blocks without routes of their own. */
    private static final Set<String> NOT_ROUTES = Set.of("direct", "resolve", "def");

    private final List<Route> routes = new ArrayList<>();
    private final Map<String, List<Statement>> concerns = new HashMap<>();

    private RailsRoutes() {
    }

    /**
     * Reads a file.
     *
     * @param source Ruby code
     * @return its routes in order
     */
    static List<Route> read(String source) {
        RailsRoutes reader = new RailsRoutes();
        reader.run(tree(source), Scope.plain("", "", null, null));
        return new ArrayList<>(new LinkedHashSet<>(reader.routes));
    }

    private void run(List<Statement> statements, Scope scope) {
        for (Statement statement : statements) {
            Matcher keyword = KEYWORD.matcher(statement.text());
            if (ONLY_IN_TESTS.matcher(statement.text()).matches()) {
                continue;
            }
            if (!keyword.find()) {
                run(statement.children(), scope);
                continue;
            }
            List<String> positional = new ArrayList<>();
            Map<String, String> options = new HashMap<>();
            arguments(statement.text(), keyword, positional, options);
            String name = keyword.group(1);
            switch (name) {
                case "resources", "resource" -> positional.forEach(resource -> resource(name.equals("resources"), text(resource), options, statement, scope));
                case "namespace" -> positional.stream().findFirst().map(RailsRoutes::text).ifPresent(space ->
                    run(statement.children(), scope(scope, option(options, "path").orElse(space), option(options, "module").orElse(space), options)));
                case "scope" -> run(statement.children(), scope(scope, positional.isEmpty() ? option(options, "path").orElse("")
                    : positional.stream().map(RailsRoutes::text).reduce("", RouteGroups::join), option(options, "module").orElse(""), options));
                case "controller" -> run(statement.children(), Scope.plain(scope.inside(), scope.module(),
                    positional.isEmpty() ? scope.controller() : text(positional.getFirst()), scope.shallow()));
                case "member" -> run(statement.children(), scope.as(Kind.MEMBER));
                case "collection" -> run(statement.children(), scope.as(Kind.COLLECTION));
                case "concern" -> positional.stream().findFirst().ifPresent(concern -> concerns.put(text(concern), statement.children()));
                case "concerns" -> positional.forEach(list -> words(list).forEach(concern -> run(concerns.getOrDefault(concern, List.of()), scope)));
                case "root" -> add("GET", scope.inside().isEmpty() ? "/" : scope.inside(), option(options, "to")
                    .orElse(positional.isEmpty() ? "unknown" : text(positional.getFirst())));
                case "match" -> verbs(options).forEach(verb -> single(verb, positional, options, scope));
                default -> {
                    if (VERBS.contains(name)) {
                        single(name.toUpperCase(Locale.ROOT), positional, options, scope);
                    } else if (!NOT_ROUTES.contains(name)) {
                        run(statement.children(), scope);
                    }
                }
            }
        }
    }

    private static Scope scope(Scope around, String path, String module, Map<String, String> options) {
        String full = RouteGroups.join(around.inside(), path);
        return Scope.plain(full, modules(around.module(), module), option(options, "controller").orElse(null),
            around.shallow() == null ? null : RouteGroups.join(around.shallow(), path));
    }

    private void resource(boolean isPlural, String name, Map<String, String> options, Statement statement, Scope scope) {
        String end = option(options, "path").orElse(name);
        String path = RouteGroups.join(scope.inside(), end);
        boolean isShallow = scope.shallow() != null && isPlural;
        String one = !isPlural ? path : (isShallow ? RouteGroups.join(scope.shallow(), end) : path) + "/:" + option(options, "param").orElse("id");
        String nested = !isPlural ? path : (isShallow ? RouteGroups.join(scope.shallow(), end) : path) + "/:" + singular(name) + "_"
            + option(options, "param").orElse("id");
        String module = modules(scope.module(), option(options, "module").orElse(""));
        String controller = option(options, "controller").orElse(name);
        Set<String> only = options.containsKey("only") ? words(options.get("only")) : null;
        Set<String> except = options.containsKey("except") ? words(options.get("except")) : Set.of();
        for (Action action : ACTIONS) {
            if ((only == null || only.contains(action.name())) && !except.contains(action.name()) && (isPlural || !action.name().equals("index"))) {
                add(action.method(), (action.isOne() ? one : path) + action.end(), modules(module, controller) + "#" + action.name());
            }
        }
        boolean startsShallow = scope.shallow() == null && "true".equals(options.get("shallow"));
        Scope inside = new Scope(isPlural ? Kind.RESOURCES : Kind.RESOURCE, path, one, nested, module, controller,
            startsShallow ? scope.inside() : scope.shallow());
        if (options.containsKey("concerns")) {
            words(options.get("concerns")).forEach(concern -> run(concerns.getOrDefault(concern, List.of()), inside));
        }
        run(statement.children(), inside);
    }

    /** Adds a route such as {@code get :preview, on: :member} or {@code get "about" => "pages#about"}. */
    private void single(String method, List<String> positional, Map<String, String> options, Scope scope) {
        String base = switch (option(options, "on").orElse("")) {
            case "member" -> scope.member();
            case "collection" -> scope.path();
            case "new" -> scope.path() + "/new";
            default -> scope.inside();
        };
        for (String written : positional) {
            Matcher shortRoute = SHORT_ROUTE.matcher(written);
            boolean isShort = shortRoute.matches();
            String path = text(isShort ? shortRoute.group(1) : written);
            Optional<String> target = isShort ? Optional.of(text(shortRoute.group(2))) : option(options, "to");
            String action = target.filter(to -> to.contains("#")).map(to -> modules(scope.module(), to)).or(() ->
                option(options, "controller").or(() -> Optional.ofNullable(scope.controller())).map(controller ->
                    modules(scope.module(), controller) + "#" + target.or(() -> option(options, "action"))
                        .orElse(path.substring(path.lastIndexOf('/') + 1)))).orElse("unknown");
            // The format at the end is in all Rails routes and can be left out, and so can other parts in brackets
            add(method, RouteGroups.join(base, OPTIONAL.matcher(path.replace("(.:format)", "")).replaceAll("$1")), action);
        }
    }

    private void add(String method, String path, String action) {
        routes.add(new Route(method, path.startsWith("/") ? path : "/" + path, action));
    }

    private static List<String> verbs(Map<String, String> options) {
        Set<String> verbs = words(options.getOrDefault("via", ":all"));
        return verbs.contains("all") ? List.of(RouteGroups.ANY) : verbs.stream().map(verb -> verb.toUpperCase(Locale.ROOT)).toList();
    }

    private static void arguments(String statement, Matcher keyword, List<String> positional, Map<String, String> options) {
        String text = statement.substring(keyword.end(1)).strip();
        if (!keyword.group(2).isEmpty()) {
            text = String.join(", ", SourceText.arguments(text, 0));
        }
        text = text.replaceFirst("\\s*(?:\\bdo|\\{)\\s*(?:\\|[^|]*\\|)?$", "").replaceFirst("\\s+(?:if|unless)\\s+[^'\"]*$", "");
        for (String argument : SourceText.split(text)) {
            Matcher option = OPTION.matcher(argument);
            if (option.matches()) {
                options.put(option.group(1) == null ? option.group(2) : option.group(1), option.group(3).strip());
            } else {
                positional.add(argument);
            }
        }
    }

    /** Returns an option that is a text or a symbol. */
    private static Optional<String> option(Map<String, String> options, String name) {
        return Optional.ofNullable(options.get(name)).filter(value -> value.matches(":\\w+|(['\"]).*\\1")).map(RailsRoutes::text);
    }

    private static String text(String expression) {
        return SourceText.literal(expression).orElse(expression.replaceFirst("^:", "").replaceAll("^['\"]|['\"]$", ""));
    }

    /** Returns the words in a list, such as {@code %i[index show]}, {@code [:index, :show]} or {@code :index}. */
    private static Set<String> words(String list) {
        Set<String> words = new LinkedHashSet<>();
        WORD.matcher(list.replaceFirst("^%[iIwW]", "")).results().forEach(word -> words.add(word.group()));
        return words;
    }

    private static String modules(String start, String end) {
        return start.isEmpty() || end.startsWith("/") ? end.replaceFirst("^/", "") : end.isEmpty() ? start : start + "/" + end;
    }

    private static String singular(String name) {
        return name.endsWith("ies") ? name.substring(0, name.length() - 3) + "y" : name.matches(".*(?:sses|ches|shes|xes)")
            ? name.substring(0, name.length() - 2) : name.matches(".*[^s]s") ? name.substring(0, name.length() - 1) : name;
    }

    /** Puts the statements of each block under the statement that opens it. */
    private static List<Statement> tree(String source) {
        List<Statement> result = new ArrayList<>();
        Deque<List<Statement>> blocks = new ArrayDeque<>(List.of(result));
        StringBuilder statement = new StringBuilder();
        for (String line : source.split("\\R")) {
            String code = withoutComment(line).strip();
            if (code.isEmpty()) {
                continue;
            }
            statement.append(statement.isEmpty() ? "" : " ").append(code.replaceFirst("\\\\$", ""));
            String text = statement.toString();
            boolean opens = OPENS.matcher(text).matches();
            if (!opens && (CONTINUES.matcher(text).matches() || depth(text) > 0)) {
                continue;
            }
            statement.setLength(0);
            if (text.matches("(?:end|\\}).*")) {
                if (blocks.size() > 1) {
                    blocks.pop();
                }
                continue;
            }
            Statement found = new Statement(text, new ArrayList<>());
            blocks.peek().add(found);
            if (opens && !text.matches(".*\\bend$")) {
                blocks.push(found.children());
            }
        }
        return result;
    }

    private static int depth(String text) {
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\'') {
                i = SourceText.textEnd(text, i) - 1;
            } else {
                depth += "([{".indexOf(c) >= 0 ? 1 : ")]}".indexOf(c) >= 0 ? -1 : 0;
            }
        }
        return depth;
    }

    private static String withoutComment(String line) {
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"' || c == '\'') {
                i = SourceText.textEnd(line, i) - 1;
            } else if (c == '#') {
                return line.substring(0, i);
            }
        }
        return line;
    }
}
