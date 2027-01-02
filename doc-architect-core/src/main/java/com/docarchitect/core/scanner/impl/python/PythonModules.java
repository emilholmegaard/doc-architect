package com.docarchitect.core.scanner.impl.python;

import com.docarchitect.core.scanner.base.SourceText;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Follows the imports between the Python modules of a project, to find the code behind a name.
 *
 * <p>It reads a module when something asks for it, so a scanner that needs a few modules doesn't read them all.</p>
 */
final class PythonModules {

    private static final Pattern FROM_IMPORT = Pattern.compile("^from\\s+(\\.*)([\\w.]*)\\s+import\\s+\\(?([^)]*)", Pattern.DOTALL);
    private static final Pattern IMPORT = Pattern.compile("^import\\s+([\\w., ]+)");
    private static final Pattern NAMED = Pattern.compile("^(\\w+)\\s*=(?!=)\\s*(.*)$", Pattern.DOTALL);
    private static final String PACKAGE = ".__init__";
    private static final String EVERYTHING = "*";

    /**
     * Something in a module.
     *
     * @param module name of the module, such as {@code app.api.users}
     * @param name variable, class or function; null for the module itself
     */
    record Name(String module, String name) {
    }

    private record Module(List<String> statements, List<PythonClasses.PythonClass> classes, Map<String, Name> imports, List<String> all) {
    }

    private final UnaryOperator<String> reader;
    private final Map<String, Module> modules = new HashMap<>();
    /** Names of all modules by their last part, without the one that stands for a package. */
    private final Map<String, List<String>> byLastPart = new HashMap<>();

    /**
     * Creates the modules of a project.
     *
     * @param names names of all modules
     * @param reader returns the code of a module
     */
    PythonModules(Collection<String> names, UnaryOperator<String> reader) {
        this.reader = reader;
        names.stream().sorted().forEach(name -> {
            modules.put(name, null);
            String plain = name.endsWith(PACKAGE) ? name.substring(0, name.length() - PACKAGE.length()) : name;
            byLastPart.computeIfAbsent(lastPart(plain), key -> new ArrayList<>()).add(name);
        });
    }

    /**
     * Creates the modules of a project.
     *
     * @param root directory of the project
     * @param files Python files
     * @return the modules
     */
    static PythonModules of(Path root, List<Path> files) {
        Map<String, Path> byName = new HashMap<>();
        files.forEach(file -> byName.put(moduleName(root, file), file));
        return new PythonModules(byName.keySet(), name -> {
            try {
                return Files.readString(byName.get(name));
            } catch (IOException e) {
                // Another encoding. Nobody imports a module that Python can't read.
                return "";
            }
        });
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
     * Returns the statements of a module.
     *
     * @param module name of the module
     * @return its statements, or none if it isn't in the project
     */
    List<String> statements(String module) {
        return module(module).map(Module::statements).orElse(List.of());
    }

    /**
     * Returns a class.
     *
     * @param type module and name of the class
     * @return the class, or empty if the project doesn't have it
     */
    Optional<PythonClasses.PythonClass> type(Name type) {
        return module(type.module()).flatMap(module -> module.classes().stream().filter(c -> c.name().equals(type.name())).findFirst());
    }

    /**
     * Returns the classes of a module.
     *
     * @param module name of the module
     * @return its classes, or none if it isn't in the project
     */
    List<PythonClasses.PythonClass> types(String module) {
        return module(module).map(Module::classes).orElse(List.of());
    }

    /**
     * Checks if a module is in the project.
     *
     * @param module name of the module
     * @return true if it is
     */
    boolean contains(String module) {
        return modules.containsKey(module);
    }

    /**
     * Finds where the value of an expression comes from, also if a package imports it again.
     *
     * @param module module with the expression
     * @param expression a name, such as {@code users.router}
     * @return the module that creates it and its name there
     */
    Name resolve(String module, String expression) {
        int dot = expression.lastIndexOf('.');
        String variable = expression.substring(dot + 1);
        String current = module;
        if (dot >= 0) {
            String object = expression.substring(0, dot);
            Name imported = imports(module).get(object);
            current = known(imported == null ? object : imported.name() == null ? imported.module()
                : join(imported.module(), imported.name()), module);
        }
        return resolve(current, variable, 0);
    }

    private Name resolve(String module, String variable, int step) {
        Name imported = imports(module).get(variable);
        if (step >= 10) {
            return new Name(module, variable);
        }
        if (imported != null && imported.name() != null) {
            return resolve(known(imported.module(), module), imported.name(), step + 1);
        }
        for (String everything : imported != null || defines(module, variable) ? List.<String>of() : all(module)) {
            Name found = resolve(known(everything, module), variable, step + 1);
            if (defines(found.module(), found.name())) {
                return found;
            }
        }
        return new Name(module, variable);
    }

    private boolean defines(String module, String variable) {
        Pattern definition = Pattern.compile("^(?:(?:async\\s+)?def\\s+|class\\s+)?" + Pattern.quote(variable) + "\\s*(?:[(:=\\[]|$).*", Pattern.DOTALL);
        return statements(module).stream().anyMatch(statement -> definition.matcher(statement).matches());
    }

    /**
     * Finds a module by the name that code uses, which starts at a source directory such as {@code src}.
     *
     * @param name name in an import
     * @param importer module with the import
     * @return its full name, or the same name if it isn't in the project
     */
    String known(String name, String importer) {
        for (String candidate : List.of(name, name + PACKAGE)) {
            if (modules.containsKey(candidate)) {
                return candidate;
            }
        }
        return byLastPart.getOrDefault(lastPart(name), List.of()).stream()
            .filter(module -> module.endsWith("." + name) || module.endsWith("." + name + PACKAGE))
            .max(Comparator.<String>comparingInt(module -> common(module, importer))
                .thenComparing(Comparator.reverseOrder())).orElse(name);
    }

    /**
     * Returns an argument of a call by its name.
     *
     * @param arguments arguments
     * @param name name
     * @return the expression
     */
    static Optional<String> named(List<String> arguments, String name) {
        return arguments.stream().map(NAMED::matcher).filter(Matcher::find).filter(match -> match.group(1).equals(name))
            .map(match -> match.group(2).trim()).findFirst();
    }

    /**
     * Returns an argument of a call by its position.
     *
     * @param arguments arguments
     * @param index position among the arguments without a name
     * @return the expression
     */
    static Optional<String> positional(List<String> arguments, int index) {
        return arguments.stream().filter(argument -> !NAMED.matcher(argument).find()).skip(index).findFirst();
    }

    /**
     * Returns the value of a text.
     *
     * @param expression for example {@code r"users"}
     * @return the text without quotes, or empty for any other expression
     */
    static Optional<String> text(String expression) {
        return SourceText.literal(expression.replaceFirst("^[rbuRBU](?=['\"])", ""));
    }

    private Optional<Module> module(String name) {
        if (!modules.containsKey(name)) {
            return Optional.empty();
        }
        Module known = modules.get(name);
        if (known == null) {
            known = read(name, reader.apply(name));
            modules.put(name, known);
        }
        return Optional.of(known);
    }

    private Map<String, Name> imports(String module) {
        return module(module).map(Module::imports).orElse(Map.of());
    }

    private List<String> all(String module) {
        return module(module).map(Module::all).orElse(List.of());
    }

    private static Module read(String module, String source) {
        List<String> statements = PythonClasses.statements(source);
        Map<String, Name> names = new HashMap<>();
        List<String> all = new ArrayList<>();
        for (String statement : statements) {
            Matcher from = FROM_IMPORT.matcher(statement);
            Matcher whole = IMPORT.matcher(statement);
            if (from.find()) {
                String origin = join(packageOf(module, from.group(1).length()), from.group(2));
                for (String part : from.group(3).split(",")) {
                    String[] words = part.trim().split("\\s+as\\s+");
                    if (words[0].trim().equals(EVERYTHING)) {
                        all.add(origin);
                    } else {
                        names.put(words[words.length - 1].trim(), new Name(origin, words[0].trim()));
                    }
                }
            } else if (whole.find()) {
                for (String part : whole.group(1).split(",")) {
                    String[] words = part.trim().split("\\s+as\\s+");
                    names.put(words[words.length - 1].trim(), new Name(words[0].trim(), null));
                }
            }
        }
        return new Module(statements, PythonClasses.read(source), names, all);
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

    private static String lastPart(String name) {
        return name.substring(name.lastIndexOf('.') + 1);
    }
}
