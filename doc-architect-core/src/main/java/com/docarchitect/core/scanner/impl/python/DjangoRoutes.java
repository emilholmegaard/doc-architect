package com.docarchitect.core.scanner.impl.python;

import com.docarchitect.core.scanner.base.RouteGroups;
import com.docarchitect.core.scanner.base.SourceText;
import com.docarchitect.core.scanner.impl.python.PythonClasses.PythonClass;
import com.docarchitect.core.scanner.impl.python.PythonModules.Name;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads the routes that Django modules have in {@code urlpatterns}, and the ones that they include.
 */
final class DjangoRoutes {

    /**
     * A route.
     *
     * @param method HTTP method
     * @param path path
     * @param handler class or function that handles it
     */
    record Route(String method, String path, String handler) {

        private Route under(String prefix) {
            return new Route(method, prefix + path, handler);
        }
    }

    private static final String PATTERNS = "urlpatterns";
    private static final String NAME = "\\w+(?:\\.\\w+)*";
    private static final Pattern CALL = Pattern.compile("^(" + NAME + ")\\s*(\\()");
    private static final Pattern AS_VIEW = Pattern.compile("(" + NAME + ")\\.as_view\\s*(\\()");
    private static final Pattern REGISTER = Pattern.compile("^(\\w+)\\.register\\s*(\\()");
    private static final Pattern NESTED = Pattern.compile("^(\\w+)\\s*(?::[^=]+)?=\\s*(?:\\w+\\.)*Nested\\w*Router\\s*(\\()");
    private static final Pattern FUNCTION = Pattern.compile("^(?:async\\s+)?def\\s+(\\w+)");
    private static final Pattern DECORATED_METHODS = Pattern.compile("^@(?:\\w+\\.)*(?:api_view|require_http_methods)\\s*(\\()");
    private static final Pattern REQUIRED = Pattern.compile("^@(?:\\w+\\.)*require_(GET|POST|safe)\\b");
    private static final Pattern ACTION = Pattern.compile("^@(?:\\w+\\.)*action\\b\\s*(\\()?");
    private static final Pattern WORD = Pattern.compile("['\"](\\w+)['\"]");
    private static final Pattern DICTIONARY_KEY = Pattern.compile("['\"](\\w+)['\"]\\s*:");
    private static final Pattern CONVERTER = Pattern.compile("<(?:\\w+:)?(\\w+)>");
    private static final Pattern GROUP_NAME = Pattern.compile("^\\?P<(\\w+)>");
    private static final Set<String> VERBS = Set.of("get", "post", "put", "patch", "delete");
    private static final List<String> READ = List.of("list", "retrieve");
    private static final List<String> ALL_ACTIONS = List.of("list", "create", "retrieve", "update", "partial_update", "destroy");
    private static final Map<String, String> ACTION_METHODS = Map.of("list", "GET", "create", "POST", "retrieve", "GET",
        "update", "PUT", "partial_update", "PATCH", "destroy", "DELETE");
    private static final Set<String> COLLECTION_ACTIONS = Set.of("list", "create");
    /** What the classes of Django REST Framework can do, by a word in their names. */
    private static final Map<String, List<String>> ACTIONS_BY_WORD = Map.of("List", List.of("list"), "Create", List.of("create"),
        "Retrieve", List.of("retrieve"), "Update", List.of("update", "partial_update"), "Destroy", List.of("destroy"));
    private static final Set<String> FORM_VIEWS = Set.of("FormView", "CreateView", "UpdateView", "DeleteView", "LoginView",
        "PasswordResetView", "PasswordResetConfirmView", "PasswordChangeView");

    private final PythonModules modules;
    private final Set<Name> reading = new HashSet<>();
    private final Set<Name> included = new HashSet<>();
    private final Map<Name, List<Route>> known = new LinkedHashMap<>();

    /**
     * Creates the routes of a project.
     *
     * @param modules modules of the project
     */
    DjangoRoutes(PythonModules modules) {
        this.modules = modules;
    }

    /**
     * Reads the routes of the modules that no other module includes.
     *
     * @param candidates modules with {@code urlpatterns}
     * @param roots modules that the settings name as the start of all routes; empty if they don't name any
     * @return the routes without duplicates
     */
    List<Route> read(List<String> candidates, Set<String> roots) {
        List<String> starts = candidates.stream().filter(roots::contains).toList();
        candidates.forEach(module -> variable(new Name(module, PATTERNS)));
        return candidates.stream()
            .filter(module -> starts.isEmpty() ? !included.contains(new Name(module, PATTERNS)) : starts.contains(module))
            .flatMap(module -> variable(new Name(module, PATTERNS)).stream()).distinct().toList();
    }

    /** Returns the routes in a variable. Code can add to it several times, also in conditions. */
    private List<Route> variable(Name name) {
        if (known.containsKey(name)) {
            return known.get(name);
        }
        List<Route> routes = new ArrayList<>();
        if (reading.add(name)) {
            Pattern change = Pattern.compile("^" + Pattern.quote(name.name()) + "\\s*(?::[^=]+)?(?:\\+?=(?!=)|\\.(?:append|extend)(?=\\())\\s*(.*)$",
                Pattern.DOTALL);
            for (String statement : modules.statements(name.module())) {
                Matcher matcher = change.matcher(statement);
                if (matcher.matches()) {
                    routes.addAll(routes(name.module(), matcher.group(1).strip()));
                }
            }
            reading.remove(name);
            known.put(name, routes);
        }
        return routes;
    }

    private List<Route> routes(String module, String expression) {
        List<String> terms = terms(expression);
        if (terms.size() > 1) {
            return terms.stream().flatMap(term -> routes(module, term).stream()).toList();
        }
        if (expression.startsWith("*")) {
            return routes(module, expression.substring(1).strip());
        }
        if (expression.startsWith("[") || expression.startsWith("(")) {
            return SourceText.arguments(expression, 0).stream().flatMap(item -> routes(module, item).stream()).toList();
        }
        Matcher call = CALL.matcher(expression);
        if (call.find()) {
            List<String> arguments = SourceText.arguments(expression, call.start(2));
            return switch (lastPart(call.group(1))) {
                case "path" -> route(module, arguments, false);
                case "re_path", "url" -> route(module, arguments, true);
                case "include" -> include(module, arguments);
                case "format_suffix_patterns" -> arguments.isEmpty() ? List.of() : routes(module, arguments.getFirst());
                case "i18n_patterns" -> arguments.stream().filter(argument -> !argument.matches("(?s)\\w+\\s*=.*"))
                    .flatMap(argument -> routes(module, argument).stream()).map(route -> route.under("{language}/")).toList();
                default -> List.of();
            };
        }
        if (!expression.matches(NAME)) {
            return List.of();
        }
        if (expression.endsWith(".urls")) {
            Name router = modules.resolve(module, expression.substring(0, expression.length() - ".urls".length()));
            List<Route> routes = router(router);
            if (!routes.isEmpty()) {
                return routes;
            }
        }
        return variable(included(modules.resolve(module, expression)));
    }

    private Name included(Name name) {
        included.add(name);
        return name;
    }

    private List<Route> include(String module, List<String> arguments) {
        if (arguments.isEmpty()) {
            return List.of();
        }
        String argument = arguments.getFirst();
        Optional<String> text = PythonModules.text(argument);
        if (text.isPresent()) {
            return variable(included(new Name(modules.known(text.get(), module), PATTERNS)));
        }
        if (argument.startsWith("(")) { // The routes and the name of the app
            return include(module, SourceText.arguments(argument, 0).stream().limit(1).toList());
        }
        List<Route> routes = routes(module, argument);
        return routes.isEmpty() && argument.matches(NAME)
            ? variable(included(modules.resolve(module, argument + "." + PATTERNS))) : routes;
    }

    private List<Route> route(String module, List<String> arguments, boolean isExpression) {
        Optional<String> target = PythonModules.named(arguments, "view").or(() -> PythonModules.positional(arguments, 1));
        if (target.isEmpty()) {
            return List.of();
        }
        String written = PythonModules.named(arguments, "route").or(() -> PythonModules.positional(arguments, 0))
            .flatMap(PythonModules::text).orElse("");
        String path = isExpression ? plain(written) : CONVERTER.matcher(written).replaceAll("{$1}");
        String view = target.get();
        Matcher call = CALL.matcher(view);
        boolean includes = call.find() && lastPart(call.group(1)).equals("include") || view.startsWith("(")
            || view.matches(NAME + "\\.urls");
        if (includes) {
            return routes(module, view.startsWith("(") ? "include" + "(" + view + ")" : view).stream()
                .map(route -> route.under(path)).toList();
        }
        Matcher asView = AS_VIEW.matcher(view);
        if (asView.find()) {
            Name type = modules.resolve(module, asView.group(1));
            return methods(type, SourceText.arguments(view, asView.start(2))).stream()
                .map(method -> new Route(method, path, handler(type))).toList();
        }
        // Functions can have others around them, such as csrf_exempt(view)
        String function = view.replaceFirst("(?s)^.*\\(\\s*(" + NAME + ")\\s*\\)+$", "$1");
        Name name = function.matches(NAME) ? modules.resolve(module, function) : new Name(module, "?");
        return functionMethods(name).stream().map(method -> new Route(method, path, handler(name))).toList();
    }

    private Set<String> methods(Name type, List<String> arguments) {
        Set<String> methods = new TreeSet<>();
        arguments.stream().filter(argument -> argument.startsWith("{")).findFirst().or(() -> PythonModules.named(arguments, "actions"))
            .ifPresent(actions -> DICTIONARY_KEY.matcher(actions).results().forEach(key -> methods.add(key.group(1).toUpperCase(Locale.ROOT))));
        if (!methods.isEmpty()) {
            return methods;
        }
        Set<String> able = viewMethods(type, new HashSet<>());
        Optional<String> allowed = PythonModules.named(arguments, "http_method_names").or(() -> assignment(type, "http_method_names", new HashSet<>()));
        Set<String> names = allowed.map(DjangoRoutes::words).orElse(Set.of());
        if (!names.isEmpty()) {
            Set<String> both = new TreeSet<>(names);
            both.removeIf(name -> !VERBS.contains(name.toLowerCase(Locale.ROOT)));
            if (!able.isEmpty()) {
                both.retainAll(able);
            }
            return both.isEmpty() ? able : both;
        }
        return able.isEmpty() ? Set.of("GET") : able;
    }

    /** Returns the HTTP methods that a class has a method for. */
    private Set<String> viewMethods(Name type, Set<Name> seen) {
        Set<String> methods = new TreeSet<>();
        Optional<PythonClass> known = modules.type(type);
        if (known.isEmpty()) {
            return libraryMethods(type.name());
        }
        if (seen.add(type)) {
            known.get().methods().stream().map(PythonClasses.Method::name).filter(VERBS::contains)
                .forEach(name -> methods.add(name.toUpperCase(Locale.ROOT)));
            known.get().bases().forEach(base -> methods.addAll(viewMethods(modules.resolve(type.module(), base), seen)));
        }
        return methods;
    }

    private static Set<String> libraryMethods(String type) {
        Set<String> methods = new TreeSet<>();
        if (type.endsWith("APIView")) {
            libraryActions(type).forEach(action -> methods.add(ACTION_METHODS.get(action)));
        } else if (FORM_VIEWS.contains(type)) {
            methods.addAll(Set.of("GET", "POST"));
        } else if (type.matches("(?:Template|Redirect|List|Detail|Archive\\w*)View")) {
            methods.add("GET");
        }
        return methods;
    }

    private static List<String> libraryActions(String type) {
        return switch (type) {
            case "ModelViewSet" -> ALL_ACTIONS;
            case "ReadOnlyModelViewSet" -> READ;
            default -> type.matches("(?:List|Create|Retrieve|Update|Destroy)+(?:APIView|ModelMixin)")
                ? ACTIONS_BY_WORD.entrySet().stream().filter(entry -> type.contains(entry.getKey()))
                    .flatMap(entry -> entry.getValue().stream()).toList() : List.of();
        };
    }

    private Set<String> functionMethods(Name function) {
        List<String> decorators = new ArrayList<>();
        for (String statement : modules.statements(function.module())) {
            if (statement.startsWith("@")) {
                decorators.add(statement);
                continue;
            }
            Matcher definition = FUNCTION.matcher(statement);
            if (definition.find() && definition.group(1).equals(function.name())) {
                Set<String> methods = new TreeSet<>();
                for (String decorator : decorators) {
                    Matcher list = DECORATED_METHODS.matcher(decorator);
                    Matcher required = REQUIRED.matcher(decorator);
                    if (list.find()) {
                        methods.addAll(words(decorator.substring(list.start(1))));
                    } else if (required.find()) {
                        methods.add(required.group(1).equals("safe") ? "GET" : required.group(1));
                    }
                }
                return methods.isEmpty() ? Set.of("GET") : methods;
            }
            decorators.clear();
        }
        return Set.of("GET");
    }

    /** Returns the routes that a router of Django REST Framework makes for the classes that code registers in it. */
    private List<Route> router(Name router) {
        List<Route> routes = new ArrayList<>();
        String start = "";
        for (String statement : modules.statements(router.module())) {
            Matcher nested = NESTED.matcher(statement);
            Matcher register = REGISTER.matcher(statement);
            if (nested.find() && nested.group(1).equals(router.name())) {
                start = parent(SourceText.arguments(statement, nested.start(2)));
            } else if (register.find() && register.group(1).equals(router.name())) {
                List<String> arguments = SourceText.arguments(statement, register.start(2));
                String prefix = start + PythonModules.named(arguments, "prefix").or(() -> PythonModules.positional(arguments, 0))
                    .flatMap(PythonModules::text).map(DjangoRoutes::plain).orElse("");
                PythonModules.named(arguments, "viewset").or(() -> PythonModules.positional(arguments, 1))
                    .filter(view -> view.matches(NAME))
                    .ifPresent(view -> viewSet(modules.resolve(router.module(), view), prefix, routes));
            }
        }
        return routes;
    }

    private static String parent(List<String> arguments) {
        String path = PythonModules.named(arguments, "parent_prefix").or(() -> PythonModules.positional(arguments, 1))
            .flatMap(PythonModules::text).orElse("");
        String key = PythonModules.named(arguments, "lookup").flatMap(PythonModules::text).orElse("nested");
        return path + "/{" + key + "_pk}/";
    }

    private void viewSet(Name type, String prefix, List<Route> routes) {
        Set<String> allowed = assignment(type, "http_method_names", new HashSet<>()).map(DjangoRoutes::words).orElse(Set.of());
        String key = assignment(type, "lookup_url_kwarg", new HashSet<>()).or(() -> assignment(type, "lookup_field", new HashSet<>()))
            .flatMap(PythonModules::text).orElse("pk");
        String one = RouteGroups.join(prefix, "{" + key + "}") + "/";
        String many = prefix.isEmpty() ? "" : prefix + "/";
        for (Map.Entry<String, List<String>> action : actions(type, new HashSet<>()).entrySet()) {
            String method = ACTION_METHODS.get(action.getKey());
            if (method != null) {
                routes.add(new Route(method, COLLECTION_ACTIONS.contains(action.getKey()) ? many : one, handler(type)));
                continue;
            }
            for (String decorator : action.getValue()) {
                Matcher extra = ACTION.matcher(decorator);
                if (extra.find()) {
                    List<String> arguments = extra.group(1) == null ? List.of() : SourceText.arguments(decorator, extra.start(1));
                    String path = PythonModules.named(arguments, "url_path").flatMap(PythonModules::text).map(DjangoRoutes::plain)
                        .orElse(action.getKey());
                    boolean isOne = PythonModules.named(arguments, "detail").filter("True"::equals).isPresent();
                    Set<String> methods = PythonModules.named(arguments, "methods").map(DjangoRoutes::words).orElse(Set.of("GET"));
                    methods.forEach(name -> routes.add(new Route(name, (isOne ? one : many) + path + "/", handler(type) + "." + action.getKey())));
                }
            }
        }
        if (!allowed.isEmpty()) {
            routes.removeIf(route -> route.handler().startsWith(handler(type)) && !allowed.contains(route.method()));
        }
    }

    /** Returns the actions of a class with their decorators, also those of its base classes. */
    private Map<String, List<String>> actions(Name type, Set<Name> seen) {
        Map<String, List<String>> result = new LinkedHashMap<>();
        Optional<PythonClass> known = modules.type(type);
        if (known.isEmpty()) {
            libraryActions(type.name()).stream().sorted().forEach(action -> result.put(action, List.of()));
        } else if (seen.add(type)) {
            known.get().methods().stream()
                .filter(method -> ACTION_METHODS.containsKey(method.name())
                    || method.decorators().stream().anyMatch(decorator -> ACTION.matcher(decorator).find()))
                .forEach(method -> result.put(method.name(), method.decorators()));
            known.get().bases().forEach(base -> actions(modules.resolve(type.module(), base), seen).forEach(result::putIfAbsent));
        }
        return result;
    }

    private Optional<String> assignment(Name type, String variable, Set<Name> seen) {
        Optional<PythonClass> known = seen.add(type) ? modules.type(type) : Optional.empty();
        return known.flatMap(found -> Stream.concat(
            found.assignments().stream().filter(assignment -> assignment.name().equals(variable)).map(PythonClasses.Assignment::value),
            found.bases().stream().flatMap(base -> assignment(modules.resolve(type.module(), base), variable, seen).stream())).findFirst());
    }

    /** Turns a regular expression into a path, such as {@code ^users/(?P<pk>\d+)/$} into {@code users/{pk}/}. */
    private static String plain(String expression) {
        StringBuilder path = new StringBuilder();
        int position = 0;
        while (position < expression.length()) {
            char c = expression.charAt(position);
            if (c == '(') {
                int end = groupEnd(expression, position);
                String group = expression.substring(position + 1, Math.max(position + 1, end - 1));
                Matcher name = GROUP_NAME.matcher(group);
                path.append(name.find() ? "{" + name.group(1) + "}" : group.startsWith("?") ? "" : "{value}");
                position = end;
            } else {
                if (c == '\\' && position + 1 < expression.length()) {
                    position++;
                    if (!Character.isLetter(expression.charAt(position))) {
                        path.append(expression.charAt(position));
                    }
                } else if ("^$?*+".indexOf(c) < 0) {
                    path.append(c);
                }
                position++;
            }
        }
        return path.toString();
    }

    private static int groupEnd(String expression, int open) {
        int depth = 0;
        boolean inSet = false;
        for (int i = open; i < expression.length(); i++) {
            char c = expression.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == '[' || c == ']') {
                inSet = c == '[';
            } else if (!inSet && c == '(') {
                depth++;
            } else if (!inSet && c == ')' && --depth == 0) {
                return i + 1;
            }
        }
        return expression.length();
    }

    /** Splits an expression at the plus signs that aren't in brackets. */
    private static List<String> terms(String expression) {
        List<String> terms = new ArrayList<>();
        int start = 0;
        int position = 0;
        while (position < expression.length()) {
            char c = expression.charAt(position);
            if ("([{".indexOf(c) >= 0) {
                int close = SourceText.closing(expression, position);
                position = close < 0 ? expression.length() : close + 1;
            } else {
                if (c == '+') {
                    terms.add(expression.substring(start, position).strip());
                    start = position + 1;
                }
                position++;
            }
        }
        terms.add(expression.substring(start).strip());
        return terms.stream().filter(term -> !term.isEmpty()).toList();
    }

    private static Set<String> words(String list) {
        Set<String> words = new TreeSet<>();
        WORD.matcher(list).results().forEach(word -> words.add(word.group(1).toUpperCase(Locale.ROOT)));
        return words;
    }

    private static String handler(Name name) {
        return name.module().replaceFirst("\\.__init__$", "") + "." + name.name();
    }

    private static String lastPart(String name) {
        return name.substring(name.lastIndexOf('.') + 1);
    }
}
