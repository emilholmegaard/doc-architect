package com.docarchitect.core.scanner.impl.python;

import com.docarchitect.core.scanner.base.RouteGroups;
import com.docarchitect.core.scanner.base.SourceText;
import com.docarchitect.core.scanner.impl.python.PythonModules.Name;

import java.nio.file.Path;
import java.util.Collection;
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
    private static final Pattern CONSTANT = Pattern.compile("^(\\w+)\\s*(?::[^=]+)?=\\s*([frbu]?['\"][^'\"{}]*['\"])$");

    private record Place(Name parent, String prefix, boolean isComplete) {
    }

    private final Map<Name, String> own = new HashMap<>();
    private final Map<Name, Set<Place>> places = new HashMap<>();
    private final PythonModules modules;
    /** Texts by name, such as {@code API_V1_STR} in the settings. */
    private final Map<String, Set<String>> constants = new HashMap<>();

    /**
     * Reads the routers of a project.
     *
     * @param sources code of each file by its module name, such as {@code app.api.users}
     */
    PythonRouters(Map<String, String> sources) {
        this(new PythonModules(sources.keySet(), sources::get), sources.keySet());
    }

    private PythonRouters(PythonModules modules, Collection<String> names) {
        this.modules = modules;
        names.forEach(this::readConstants);
        names.forEach(this::readPlaces);
    }

    /**
     * Reads the routers of a project.
     *
     * @param root directory of the project
     * @param files Python files
     * @return the routers
     */
    static PythonRouters read(Path root, List<Path> files) {
        return new PythonRouters(PythonModules.of(root, files),
            files.stream().map(file -> PythonModules.moduleName(root, file)).sorted().toList());
    }

    /**
     * Returns the paths before the routes of a router.
     *
     * @param module module of the route
     * @param variable variable in the decorator
     * @return one path for each place that includes the router, or the router's own path if none does
     */
    Set<String> prefixes(String module, String variable) {
        return prefixes(new Name(module, variable), new HashSet<>());
    }

    private Set<String> prefixes(Name router, Set<Name> visited) {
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

    private void readConstants(String module) {
        for (String statement : modules.statements(module)) {
            Matcher constant = CONSTANT.matcher(statement);
            if (constant.find()) {
                SourceText.literal(constant.group(2)).ifPresent(text ->
                    constants.computeIfAbsent(constant.group(1), key -> new HashSet<>()).add(text));
            }
        }
    }

    private void readPlaces(String module) {
        for (String statement : modules.statements(module)) {
            Matcher router = ROUTER.matcher(statement);
            if (router.find()) {
                own.put(new Name(module, router.group(1)),
                    prefix(SourceText.arguments(statement, router.start(2))));
                continue;
            }
            Matcher include = INCLUDE.matcher(statement);
            Matcher mount = MOUNT.matcher(statement);
            if (include.find()) {
                List<String> arguments = SourceText.arguments(statement, include.start(2));
                place(module, include.group(1), PythonModules.named(arguments, "router").or(() -> PythonModules.named(arguments, "blueprint"))
                    .or(() -> PythonModules.positional(arguments, 0)), prefix(arguments), PythonModules.named(arguments, "url_prefix").isPresent());
            } else if (mount.find()) {
                List<String> arguments = SourceText.arguments(statement, mount.start(2));
                place(module, mount.group(1), PythonModules.named(arguments, "app").or(() -> PythonModules.positional(arguments, 1)),
                    text(PythonModules.named(arguments, "path").or(() -> PythonModules.positional(arguments, 0))), false);
            }
        }
    }

    private void place(String module, String parent, Optional<String> child, String prefix, boolean isComplete) {
        child.filter(name -> name.matches("\\w+(?:\\.\\w+)*")).ifPresent(name ->
            places.computeIfAbsent(modules.resolve(module, name), key -> new LinkedHashSet<>())
                .add(new Place(modules.resolve(module, parent), prefix, isComplete)));
    }

    private String text(Optional<String> expression) {
        return expression.map(value -> PythonModules.text(value).orElseGet(() -> {
            Set<String> values = value.matches("[\\w.]+")
                ? constants.getOrDefault(value.substring(value.lastIndexOf('.') + 1), Set.of()) : Set.of();
            return values.size() == 1 ? values.iterator().next() : "";
        })).orElse("");
    }

    private String prefix(List<String> arguments) {
        return text(PythonModules.named(arguments, "prefix").or(() -> PythonModules.named(arguments, "url_prefix")));
    }
}
