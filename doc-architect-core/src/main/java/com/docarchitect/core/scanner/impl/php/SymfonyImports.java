package com.docarchitect.core.scanner.impl.php;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Reads {@code config/routes.yaml} of Symfony, which has routes, and the path before the routes of whole directories:
 * <pre>{@code
 * api:
 *     resource: ../src/Api/
 *     type: attribute
 *     prefix: /api
 * }</pre>
 */
final class SymfonyImports {

    private static final Logger LOG = LoggerFactory.getLogger(SymfonyImports.class);

    /**
     * A route in the file itself.
     *
     * @param name name of the route
     * @param path path
     * @param methods HTTP methods; empty for all
     */
    record Route(String name, String path, List<String> methods) {
    }

    private record Import(Path resource, String prefix, String namePrefix) {
    }

    private final List<Import> imports = new ArrayList<>();
    private final List<Route> routes = new ArrayList<>();

    /**
     * Reads files.
     *
     * @param files files in the order that Symfony reads them
     */
    SymfonyImports(List<Path> files) {
        for (Path file : files) {
            try {
                if (new Yaml(new SafeConstructor(new LoaderOptions())).load(Files.readString(file)) instanceof Map<?, ?> entries) {
                    entries.forEach((name, entry) -> {
                        if (entry instanceof Map<?, ?> values) {
                            read(file, String.valueOf(name), values);
                        }
                    });
                }
            } catch (IOException | YAMLException e) {
                LOG.debug("Failed to read {}: {}", file, e.getMessage());
            }
        }
    }

    private void read(Path file, String name, Map<?, ?> entry) {
        Object resource = entry.get("resource") instanceof Map<?, ?> details ? details.get("path") : entry.get("resource");
        if (resource instanceof String path && !path.startsWith("@")) {
            String directory = path.replaceFirst("/?[*{].*$", "");
            imports.add(new Import(file.toAbsolutePath().resolveSibling(directory).normalize(), text(entry, "prefix"), text(entry, "name_prefix")));
        } else if (entry.get("path") instanceof String path) {
            Object methods = entry.get("methods");
            routes.add(new Route(name, path, methods instanceof Collection<?> list ? list.stream().map(String::valueOf).toList()
                : methods == null ? List.of() : List.of(String.valueOf(methods).split("\\|"))));
        }
    }

    private static String text(Map<?, ?> entry, String key) {
        return Optional.ofNullable(entry.get(key)).filter(String.class::isInstance).map(String.class::cast).orElse("");
    }

    /** Returns the routes in the files themselves. */
    List<Route> routes() {
        return routes;
    }

    /**
     * Returns the paths before the routes of a class. If a directory and another one in it are both imported, the routes of the
     * last import replace those with the same names.
     *
     * @param file file with the class
     * @return the paths; one empty path if no import has the file
     */
    Collection<String> prefixes(Path file) {
        Map<String, String> prefixes = new LinkedHashMap<>();
        Path path = file.toAbsolutePath().normalize();
        imports.stream().filter(entry -> path.startsWith(entry.resource())).forEach(entry -> prefixes.put(entry.namePrefix(), entry.prefix()));
        return prefixes.isEmpty() ? List.of("") : prefixes.values();
    }
}
