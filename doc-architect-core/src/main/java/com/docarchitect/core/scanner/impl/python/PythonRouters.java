package com.docarchitect.core.scanner.impl.python;

import com.docarchitect.core.scanner.base.RouteGroups;
import com.docarchitect.core.scanner.base.SourceText;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Knows the path before the routes of each FastAPI router and Flask blueprint.
 *
 * <p>The path comes from the router itself ({@code APIRouter(prefix="/users")}), from each place that includes it
 * ({@code api.include_router(users.router, prefix="/v1")}), and from the app that is mounted in another one
 * ({@code app.mount("/api", api)}). These can all be in different files. Blueprints work in the same way, but the path in
 * {@code app.register_blueprint(users, url_prefix="/people")} replaces their own.</p>
 */
final class PythonRouters {

    private static final String VARIABLE = "(\\w+(?:\\.\\w+)*)";
    private static final Pattern ROUTER = Pattern.compile("^(\\w+)\\s*(?::[^=]+)?=\\s*(?:\\w+\\.)*(?:\\w*APIRouter|FastAPI|Blueprint|Flask)\\s*(\\()");
    private static final Pattern INCLUDE = Pattern.compile("^" + VARIABLE + "\\.(?:include_router|register_blueprint)\\s*(\\()");
    private static final Pattern MOUNT = Pattern.compile("^" + VARIABLE + "\\.mount\\s*(\\()");
    private static final Pattern FROM_IMPORT = Pattern.compile("^from\\s+(\\.*)([\\w.]*)\\s+import\\s+\\(?([^)]*)", Pattern.DOTALL);
    private static final Pattern IMPORT = Pattern.compile("^import\\s+([\\w., ]+)");
    private static final Pattern CONSTANT = Pattern.compile("^(\\w+)\\s*(?::[^=]+)?=\\s*([frbu]?['\"][^'\"{}]*['\"])$");
    private static final Pattern NAMED = Pattern.compile("^(\\w+)\\s*=(?!=)\\s*(.*)$", Pattern.DOTALL);

    private record Router(String module, String variable) {
    }

    private record Place(Router parent, String prefix, boolean isComplete) {
    }

    private record Name(String module, String name) {
    }

    private final Map<Router, String> own = new HashMap<>();
    private final Map<Router, Set<Place>> places = new HashMap<>();
    private final Map<String, Map<String, Name>> imports = new HashMap<>();
    /** Texts by name, such as {@code API_V1_STR} in the settings. */
    private final Map<String, Set<String>> constants = new HashMap<>();

    /**
     * Reads the routers of a project.
     *
     * @param sources code of each file by its module name, such as {@code app.api.users}
     */
    PythonRouters(Map<String, String> sources) {
        Map<String, List<String>> statements = new HashMap<>();
        sources.forEach((module, source) -> statements.put(module, PythonClasses.statements(source)));
        statements.forEach(this::readNames);
        statements.forEach(this::readPlaces);
    }

    /**
     * Reads the routers of a project.
     *
     * @param root directory of the project
     * @param files Python files
     * @return the routers
     */
    static PythonRouters read(Path root, List<Path> files) {
        Map<String, String> sources = new HashMap<>();
        for (Path file : files) {
            try {
                sources.put(moduleName(root, file), Files.readString(file));
            } catch (IOException e) {
                // Another encoding. Nobody imports a module that Python can't read.
                sources.put(moduleName(root, file), "");
            }
        }
        return new PythonRouters(sources);
    }

    /**
     * Returns the name of a module.
     *
     * @param root directory of the project
     * @param file Python file
     * @return for example {@code app.api.users}
     */
    static String moduleName(Path root, Path file) {
        return root.relativize(file).toString().replaceAll("\\.py$", "").replaceAll("[/\\\\]", ".");
    }

    /**
     * Returns the paths before the routes of a router.
     *
     * @param module module of the route
     * @param variable variable in the decorator
     * @return one path for each place that includes the router, or the router's own path if none does
     */
    Set<String> prefixes(String module, String variable) {
        return prefixes(new Router(module, variable), new HashSet<>());
    }

    private Set<String> prefixes(Router router, Set<Router> visited) {
        String start = own.getOrDefault(router, "");
        Set<String> result = new LinkedHashSet<>();
        if (visited.add(router)) {
            for (Place place : places.getOrDefault(router, Set.of())) {
                prefixes(place.parent(), visited).forEach(parent ->
                    result.add(RouteGroups.join(RouteGroups.join(parent, place.prefix()), place.isComplete() ? "" : start)));
            }
            visited.remove(router);
        }
        return result.isEmpty() ? Set.of(start) : result;
    }

    private void readNames(String module, List<String> statements) {
        Map<String, Name> names = imports.computeIfAbsent(module, key -> new HashMap<>());
        for (String statement : statements) {
            Matcher constant = CONSTANT.matcher(statement);
            Matcher from = FROM_IMPORT.matcher(statement);
            Matcher whole = IMPORT.matcher(statement);
            if (constant.find()) {
                SourceText.literal(constant.group(2)).ifPresent(text ->
                    constants.computeIfAbsent(constant.group(1), key -> new HashSet<>()).add(text));
            } else if (from.find()) {
                String start = packageOf(module, from.group(1).length());
                String source = join(start, from.group(2));
                for (String part : from.group(3).split(",")) {
                    String[] words = part.trim().split("\\s+as\\s+");
                    names.put(words[words.length - 1].trim(), new Name(source, words[0].trim()));
                }
            } else if (whole.find()) {
                for (String part : whole.group(1).split(",")) {
                    String[] words = part.trim().split("\\s+as\\s+");
                    names.put(words[words.length - 1].trim(), new Name(words[0].trim(), null));
                }
            }
        }
    }

    private void readPlaces(String module, List<String> statements) {
        for (String statement : statements) {
            Matcher router = ROUTER.matcher(statement);
            if (router.find()) {
                own.put(new Router(module, router.group(1)),
                    prefix(SourceText.arguments(statement, router.start(2))));
                continue;
            }
            Matcher include = INCLUDE.matcher(statement);
            Matcher mount = MOUNT.matcher(statement);
            if (include.find()) {
                List<String> arguments = SourceText.arguments(statement, include.start(2));
                place(module, include.group(1), named(arguments, "router").or(() -> named(arguments, "blueprint"))
                    .or(() -> positional(arguments, 0)), prefix(arguments), named(arguments, "url_prefix").isPresent());
            } else if (mount.find()) {
                List<String> arguments = SourceText.arguments(statement, mount.start(2));
                place(module, mount.group(1), named(arguments, "app").or(() -> positional(arguments, 1)),
                    text(named(arguments, "path").or(() -> positional(arguments, 0))), false);
            }
        }
    }

    private void place(String module, String parent, Optional<String> child, String prefix, boolean isComplete) {
        child.filter(name -> name.matches("\\w+(?:\\.\\w+)*")).ifPresent(name ->
            places.computeIfAbsent(resolve(module, name), key -> new LinkedHashSet<>())
                .add(new Place(resolve(module, parent), prefix, isComplete)));
    }

    /** Finds the module that creates a router, which can be imported from a package that imports it again. */
    private Router resolve(String module, String expression) {
        int dot = expression.lastIndexOf('.');
        String variable = expression.substring(dot + 1);
        String current = module;
        if (dot >= 0) {
            String object = expression.substring(0, dot);
            Name imported = imports.get(module).get(object);
            current = known(imported == null ? object : imported.name() == null ? imported.module()
                : join(imported.module(), imported.name()), module);
        }
        for (int step = 0; step < 10; step++) {
            Name imported = imports.getOrDefault(current, Map.of()).get(variable);
            if (imported == null || imported.name() == null) {
                break;
            }
            current = known(imported.module(), current);
            variable = imported.name();
        }
        return new Router(current, variable);
    }

    /** Finds a module by the name that code uses, which starts at a source directory such as {@code src}. */
    private String known(String name, String importer) {
        for (String candidate : List.of(name, name + ".__init__")) {
            if (imports.containsKey(candidate)) {
                return candidate;
            }
        }
        return imports.keySet().stream().filter(module -> module.endsWith("." + name) || module.endsWith("." + name + ".__init__"))
            .max(Comparator.<String>comparingInt(module -> common(module, importer))
                .thenComparing(Comparator.reverseOrder())).orElse(name);
    }

    private static int common(String one, String other) {
        int length = 0;
        while (length < Math.min(one.length(), other.length()) && one.charAt(length) == other.charAt(length)) {
            length++;
        }
        return length;
    }

    /** Returns the package that a relative import starts at, or an empty text for an absolute one. */
    private static String packageOf(String module, int dots) {
        String result = module;
        // Names of packages have "__init__" at the end, so one dot always takes away one part
        for (int i = 0; i < dots && !result.isEmpty(); i++) {
            result = result.contains(".") ? result.substring(0, result.lastIndexOf('.')) : "";
        }
        return dots == 0 ? "" : result;
    }

    private static String join(String start, String end) {
        return start.isEmpty() ? end : end.isEmpty() ? start : start + "." + end;
    }

    private String text(Optional<String> expression) {
        return expression.map(value -> SourceText.literal(value.replaceFirst("^[rbu](?=['\"])", "")).orElseGet(() -> {
            Set<String> values = value.matches("[\\w.]+")
                ? constants.getOrDefault(value.substring(value.lastIndexOf('.') + 1), Set.of()) : Set.of();
            return values.size() == 1 ? values.iterator().next() : "";
        })).orElse("");
    }

    private String prefix(List<String> arguments) {
        return text(named(arguments, "prefix").or(() -> named(arguments, "url_prefix")));
    }

    private static Optional<String> named(List<String> arguments, String name) {
        return arguments.stream().map(NAMED::matcher).filter(Matcher::find).filter(match -> match.group(1).equals(name))
            .map(match -> match.group(2).trim()).findFirst();
    }

    private static Optional<String> positional(List<String> arguments, int index) {
        List<String> unnamed = new ArrayList<>(arguments);
        unnamed.removeIf(argument -> NAMED.matcher(argument).find());
        return index < unnamed.size() ? Optional.of(unnamed.get(index)) : Optional.empty();
    }
}
