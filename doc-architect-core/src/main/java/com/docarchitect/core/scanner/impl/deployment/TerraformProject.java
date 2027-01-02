package com.docarchitect.core.scanner.impl.deployment;

import com.docarchitect.core.scanner.impl.deployment.HclFile.Block;
import com.docarchitect.core.scanner.impl.deployment.HclFile.Expression;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The Terraform files of a project, with the modules inside each other as Terraform sees them.
 *
 * <p>A module is a directory. A service in one module often gets the address of a database in another one, through an output,
 * a variable and a secret. This class follows a value through all of them. Modules from a registry aren't in the project, so
 * they count as a single resource.</p>
 */
final class TerraformProject {

    /** Modules can't contain themselves, but a mistake in a project must not stop the scan. */
    private static final int MAX_DEPTH = 8;
    private static final int MAX_LENGTH = 200;
    private static final Pattern PART = Pattern.compile("\\$\\{([^{}]*)}");
    private static final Pattern PLAIN_REFERENCE = Pattern.compile("[a-zA-Z_][\\w-]*(\\.[\\w-]+)+");

    /** A file with its blocks. */
    record Source(Path file, List<Block> blocks) {
    }

    /** A directory of files that is used once. The same module can be used several times, with other values. */
    private record Module(Path directory, Module parent, Block call) {
    }

    /**
     * A resource, or a module that isn't in the project.
     *
     * @param kind type of the resource, or source of the module
     * @param block its block
     * @param file file with the block
     */
    record Resource(String kind, Block block, Path file, Object module) {
        // The same block in two uses of a module is two resources, and comparing whole blocks would be slow
        @Override
        public boolean equals(Object other) {
            return other instanceof Resource resource && block == resource.block && module == resource.module;
        }

        @Override
        public int hashCode() {
            return 31 * System.identityHashCode(block) + System.identityHashCode(module);
        }
    }

    private record Value(Expression expression, Module module) {
        @Override
        public boolean equals(Object other) {
            return other instanceof Value value && expression == value.expression && module == value.module;
        }

        @Override
        public int hashCode() {
            return 31 * System.identityHashCode(expression) + System.identityHashCode(module);
        }
    }

    private final Map<Path, List<Source>> directories = new TreeMap<>();
    private final Map<Module, Map<String, Resource>> resources = new IdentityHashMap<>();
    private final List<Module> modules = new ArrayList<>();
    private final Map<Module, Map<String, Module>> children = new IdentityHashMap<>();

    /**
     * Connects the modules.
     *
     * @param sources files of the project, with absolute paths
     */
    TerraformProject(Collection<Source> sources) {
        sources.forEach(source -> directories.computeIfAbsent(source.file().getParent(), key -> new ArrayList<>()).add(source));
        Set<Path> used = directories.keySet().stream()
            .flatMap(directory -> blocks(directory, "module").map(call -> local(directory, call)).filter(path -> path != null && !path.equals(directory)))
            .collect(Collectors.toSet());
        directories.keySet().stream().filter(directory -> !used.contains(directory)).forEach(directory -> open(new Module(directory, null, null), 0));
    }

    private Stream<Block> blocks(Path directory, String type) {
        return directories.getOrDefault(directory, List.of()).stream().flatMap(source -> source.blocks().stream()).filter(block -> block.type().equals(type));
    }

    /** Returns the directory of a module in this project, or null. */
    private Path local(Path directory, Block call) {
        Expression source = call.attributes().get("source");
        if (source == null || !source.text().startsWith(".")) {
            return null;
        }
        Path path = directory.resolve(source.text()).normalize();
        return directories.containsKey(path) ? path : null;
    }

    private void open(Module module, int depth) {
        Map<String, Resource> own = new LinkedHashMap<>();
        resources.put(module, own);
        modules.add(module);
        children.put(module, new LinkedHashMap<>());
        for (Source source : directories.get(module.directory())) {
            for (Block block : source.blocks()) {
                switch (block.type()) {
                    case "resource" -> own.put(block.label(0) + "." + block.label(1), new Resource(block.label(0), block, source.file(), module));
                    case "data" -> own.put("data." + block.label(0) + "." + block.label(1), new Resource("data." + block.label(0), block, source.file(), module));
                    case "module" -> {
                        Path directory = local(module.directory(), block);
                        if (directory == null) {
                            Expression from = block.attributes().get("source");
                            own.put("module." + block.label(0), new Resource(from == null ? "" : from.text(), block, source.file(), module));
                        } else if (depth < MAX_DEPTH) {
                            Module child = new Module(directory, module, block);
                            children.get(module).put(block.label(0), child);
                            open(child, depth + 1);
                        }
                    }
                    default -> { }
                }
            }
        }
    }

    /**
     * Returns all resources, once for each use of their module.
     *
     * @return resources in the order of the files
     */
    List<Resource> resources() {
        return modules.stream().flatMap(module -> resources.get(module).values().stream()).toList();
    }

    /**
     * Finds what a resource uses, also through variables, outputs and other resources.
     *
     * @param resource the resource to start at
     * @param ignored names of attributes and blocks that don't count
     * @param passesOn tells whether to look further behind a resource
     * @return the other resources, the nearest first
     */
    Set<Resource> uses(Resource resource, Set<String> ignored, Predicate<Resource> passesOn) {
        return follow(values(resource.block(), (Module) resource.module(), ignored), resource, ignored, passesOn);
    }

    /**
     * Finds what a block or value of a resource uses.
     *
     * @param resource the resource
     * @param name name of the block or attribute
     * @param passesOn tells whether to look further behind a resource
     * @return the other resources, the nearest first
     */
    Set<Resource> usesIn(Resource resource, String name, Predicate<Resource> passesOn) {
        Module module = (Module) resource.module();
        List<Value> start = new ArrayList<>();
        Expression value = resource.block().attributes().get(name);
        if (value != null) {
            start.add(new Value(value, module));
        }
        resource.block().blocks().stream().filter(block -> block.type().equals(name) || block.type().equals("dynamic") && block.label(0).equals(name))
            .forEach(block -> start.addAll(values(block, module, Set.of())));
        return follow(start, resource, Set.of(), passesOn);
    }

    private static List<Value> values(Block block, Module module, Set<String> ignored) {
        List<Value> values = new ArrayList<>();
        block.attributes().forEach((name, expression) -> {
            if (!ignored.contains(name)) {
                values.add(new Value(expression, module));
            }
        });
        block.blocks().stream().filter(inner -> !ignored.contains(inner.type())).forEach(inner -> values.addAll(values(inner, module, ignored)));
        return values;
    }

    private Set<Resource> follow(List<Value> start, Resource self, Set<String> ignored, Predicate<Resource> passesOn) {
        Set<Resource> found = new LinkedHashSet<>();
        Deque<Value> open = new ArrayDeque<>(start);
        Set<Value> seen = new HashSet<>(start);
        while (!open.isEmpty()) {
            Value value = open.removeFirst();
            List<Value> next = new ArrayList<>();
            for (String reference : value.expression().references()) {
                Resource resource = resource(reference, value.module());
                if (resource == null) {
                    next.addAll(behind(reference, value.module()));
                } else if (!resource.equals(self) && found.add(resource) && passesOn.test(resource)) {
                    next.addAll(values(resource.block(), (Module) resource.module(), ignored));
                }
            }
            next.stream().filter(seen::add).forEach(open::addLast);
        }
        return found;
    }

    private Resource resource(String reference, Module module) {
        String[] parts = reference.split("\\.");
        int start = parts[0].equals("resource") ? 1 : 0;
        int length = parts[start].equals("data") ? 3 : 2;
        return parts.length < start + length ? null
            : resources.getOrDefault(module, Map.of()).get(String.join(".", List.of(parts).subList(start, start + length)));
    }

    /** Returns what a variable, a local value or an output of a module stands for. */
    private List<Value> behind(String reference, Module module) {
        String[] parts = reference.split("\\.");
        switch (parts[0]) {
            case "var" -> {
                Expression given = module.call() == null ? null : module.call().attributes().get(parts[1]);
                if (given != null) {
                    return List.of(new Value(given, module.parent()));
                }
                return blocks(module.directory(), "variable").filter(block -> block.label(0).equals(parts[1]) && block.attributes().containsKey("default"))
                    .map(block -> new Value(block.attributes().get("default"), module)).toList();
            }
            case "local" -> {
                return blocks(module.directory(), "locals").filter(block -> block.attributes().containsKey(parts[1]))
                    .map(block -> block.attributes().get(parts[1]))
                    // "local.names.orders" only uses one value of the object
                    .map(value -> parts.length > 2 && value.entries().containsKey(parts[2]) ? value.entries().get(parts[2]) : value)
                    .map(value -> new Value(value, module)).toList();
            }
            case "module" -> {
                Module child = children.getOrDefault(module, Map.of()).get(parts[1]);
                return child == null || parts.length < 3 ? List.of() : blocks(child.directory(), "output").filter(block -> block.label(0).equals(parts[2]))
                    .filter(block -> block.attributes().containsKey("value")).map(block -> new Value(block.attributes().get("value"), child)).toList();
            }
            default -> {
                return List.of();
            }
        }
    }

    /**
     * Returns the text of a value.
     *
     * <p>What is only known when somebody runs Terraform is left out, such as the name of the environment in
     * "${var.environment}-orders".</p>
     *
     * @param resource the resource with the value
     * @param value the value, or null
     * @return its text, which can be empty
     */
    String text(Resource resource, Expression value) {
        return value == null ? "" : text(new Value(value, (Module) resource.module()), 0);
    }

    private String text(Value value, int depth) {
        Expression expression = value.expression();
        if (depth > MAX_DEPTH || expression.text().length() > MAX_LENGTH) {
            return "";
        }
        if (expression.isString()) {
            Matcher part = PART.matcher(expression.text());
            String text = part.replaceAll(match -> Matcher.quoteReplacement(referenced(match.group(1).strip(), value.module(), depth)));
            return text.contains("${") ? "" : text;
        }
        return expression.text().matches("[\\d.]+|true|false") ? expression.text() : referenced(expression.text(), value.module(), depth);
    }

    private String referenced(String reference, Module module, int depth) {
        if (!PLAIN_REFERENCE.matcher(reference).matches()) {
            return "";
        }
        // The default of a setting for the whole project is often only an example
        boolean isSetting = reference.startsWith("var.") && (module.call() == null || !module.call().attributes().containsKey(reference.split("\\.")[1]));
        return isSetting ? "" : behind(reference, module).stream().map(value -> text(value, depth + 1)).filter(text -> !text.isEmpty()).findFirst().orElse("");
    }

    /**
     * Returns the name of the module that a resource is in, as the one who uses it calls it.
     *
     * @param resource the resource
     * @return its name, or an empty text for the main module
     */
    String moduleName(Resource resource) {
        Block call = ((Module) resource.module()).call();
        return call == null ? "" : call.label(0);
    }
}
