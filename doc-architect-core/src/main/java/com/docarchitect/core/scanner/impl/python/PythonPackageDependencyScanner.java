package com.docarchitect.core.scanner.impl.python;

import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.base.AbstractPackageDependencyScanner;
import com.docarchitect.core.util.Technologies;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds dependencies between Python packages, from absolute and relative imports.
 *
 * <p>Modules directly in a top-level package count as packages of their own, because small projects keep their layers
 * there, such as {@code app/models.py} and {@code app/routes.py}.</p>
 */
public class PythonPackageDependencyScanner extends AbstractPackageDependencyScanner {

    private static final String PACKAGE_FILE = "__init__.py";
    private static final List<String> MODULE_FILES = List.of(
        "pyproject.toml", "setup.py", "setup.cfg", "requirements.txt", "Pipfile", "manage.py");
    private static final Pattern MULTILINE_STRING = Pattern.compile("\"\"\".*?\"\"\"|'''.*?'''", Pattern.DOTALL);
    private static final Pattern COMMENT_OR_CONTINUATION = Pattern.compile("#[^\\n]*|\\\\\\r?\\n");
    private static final Pattern FROM_IMPORT = Pattern.compile(
        "^[ \\t]*from[ \\t]+(\\.*[ \\t]*[\\w.]*)[ \\t]+import[ \\t]*(\\([^)]*\\)|[^\\r\\n;]+)", Pattern.MULTILINE);
    private static final Pattern IMPORT = Pattern.compile("^[ \\t]*import[ \\t]+([^\\r\\n;]+)", Pattern.MULTILINE);
    private static final Pattern ALIAS = Pattern.compile("\\s+as\\s+\\w+");
    /** Separates the module from the imported name in {@code from module import name}. */
    private static final String NAME_SEPARATOR = "#";

    @Override
    public String getId() {
        return "python-package-dependencies";
    }

    @Override
    public String getDisplayName() {
        return "Python Package Dependency Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.PYTHON);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.py");
    }

    @Override
    protected String technology() {
        return "Python";
    }

    @Override
    protected Optional<SourceFile> read(ScanContext context, Path file, String content) {
        String code = COMMENT_OR_CONTINUATION.matcher(MULTILINE_STRING.matcher(content).replaceAll("\"\"")).replaceAll(" ");
        Set<String> imports = new LinkedHashSet<>();
        Matcher fromImports = FROM_IMPORT.matcher(code);
        while (fromImports.find()) {
            String module = fromImports.group(1).replaceAll("\\s", "");
            for (String name : names(fromImports.group(2))) {
                imports.add(module + NAME_SEPARATOR + name);
            }
        }
        IMPORT.matcher(code).results().forEach(match -> imports.addAll(names(match.group(1))));

        Path module = findModule(context, file, MODULE_FILES);
        int depth = sourceRoot(module, file).relativize(file).getNameCount() - 1;
        boolean isPackageFile = file.endsWith(PACKAGE_FILE);
        String packageName = isPackageFile
            ? join(module.relativize(file.getParent())) : packageOf(module, file, depth, 1);
        return packageName.isEmpty() ? Optional.empty()
            : Optional.of(new SourceFile(file, relativePath(context, module), packageName, List.of(), imports));
    }

    private static List<String> names(String list) {
        List<String> names = new ArrayList<>();
        for (String name : ALIAS.matcher(list.replaceAll("[()]", " ")).replaceAll("").split(",")) {
            if (!name.isBlank()) {
                names.add(name.trim());
            }
        }
        return names;
    }

    /** Returns the directory that absolute imports start from. */
    private static Path sourceRoot(Path module, Path file) {
        Path directory = file.getParent();
        if (!Files.exists(directory.resolve(PACKAGE_FILE))) {
            Path src = module.resolve("src");
            return file.startsWith(src) ? src : module;
        }
        while (Files.exists(directory.resolve(PACKAGE_FILE)) && !directory.equals(module)) {
            directory = directory.getParent();
        }
        return directory;
    }

    @Override
    protected ImportResolver createResolver(ScanContext context, List<SourceFile> files) {
        Map<Path, String> packages = new HashMap<>();
        for (SourceFile file : files) {
            if (file.path().endsWith(PACKAGE_FILE)) {
                packages.put(file.path().getParent(), file.packageId());
            } else {
                packages.put(withoutExtension(file.path()), file.packageId());
            }
        }
        Map<Path, List<Path>> searchPaths = new HashMap<>();
        return (source, name) -> (name.startsWith(".") ? relativeSearchPath(source, name)
            : searchPaths.computeIfAbsent(source.path().getParent(), directory -> searchPaths(context, source))).stream()
            .flatMap(directory -> resolve(packages, directory, name.replaceFirst("^\\.+", "")).stream())
            .findFirst();
    }

    private static Path withoutExtension(Path file) {
        return file.resolveSibling(file.getFileName().toString().replaceFirst("\\.py$", ""));
    }

    private static List<Path> relativeSearchPath(SourceFile source, String name) {
        int dots = name.length() - name.replaceFirst("^\\.+", "").length();
        Path directory = source.path().getParent();
        for (int level = 1; level < dots && directory != null; level++) {
            directory = directory.getParent();
        }
        return directory == null ? List.of() : List.of(directory);
    }

    private List<Path> searchPaths(ScanContext context, SourceFile source) {
        // Inside a package, "import logging" is the library even if the package has a logging.py
        Path module = findModule(context, source.path(), MODULE_FILES);
        Set<Path> paths = new LinkedHashSet<>();
        if (!Files.exists(source.path().resolveSibling(PACKAGE_FILE))) {
            paths.add(source.path().getParent());
        }
        paths.add(sourceRoot(module, source.path()));
        paths.add(module.resolve("src"));
        directoriesAbove(context, module.resolve(PACKAGE_FILE)).forEach(paths::add);
        return List.copyOf(paths);
    }

    private static Optional<String> resolve(Map<Path, String> packages, Path directory, String name) {
        String[] parts = name.split(NAME_SEPARATOR, 2);
        Path module = parts[0].isEmpty() ? directory : directory.resolve(parts[0].replace('.', '/'));
        if (parts.length == 2 && parts[1].matches("\\w+") && packages.containsKey(module.resolve(parts[1]))) {
            return Optional.of(packages.get(module.resolve(parts[1])));
        }
        // "import a.b.c" also works if only a.b is a file, for example when c comes from an extension
        for (Path path = module; path != null && !path.equals(directory); path = path.getParent()) {
            if (packages.containsKey(path)) {
                return Optional.of(packages.get(path));
            }
        }
        return parts[0].isEmpty() ? Optional.ofNullable(packages.get(directory)) : Optional.empty();
    }
}
