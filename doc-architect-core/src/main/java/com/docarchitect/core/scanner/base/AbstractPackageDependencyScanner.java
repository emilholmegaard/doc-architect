package com.docarchitect.core.scanner.base;

import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScanStatistics;
import com.docarchitect.core.util.PackageUse;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Base class for scanners that find dependencies between the packages of a project.
 *
 * <p>A scanner reads the imports of each file. This class then finds the package that each import refers to, and
 * reports one {@link RelationshipType#IMPORTS} relationship for each pair of packages. Imports of libraries match no
 * package in the project, so they are left out.</p>
 *
 * <p>Package IDs have the form {@code module:package}, for example {@code backend:app/core}. A package in the root
 * module has no prefix. The IDs only depend on where the code is, so they are the same in every scan.</p>
 */
public abstract class AbstractPackageDependencyScanner extends AbstractScanner {

    /** Runs after the scanners that find components, entities and endpoints. */
    private static final int PRIORITY = 80;

    /** Module of each directory in the current scan, because looking for marker files is slow. */
    private final Map<Path, Path> modules = new HashMap<>();

    /**
     * A source file and its imports.
     *
     * @param path the file
     * @param module directory of the module the file belongs to, relative to the project, or an empty string
     * @param packageName name of the package inside the module
     * @param declares full names of the types in the file, if other files import types
     * @param imports imported names, in the form the scanner's {@link ImportResolver} expects
     */
    public record SourceFile(
        Path path, String module, String packageName, Collection<String> declares, Collection<String> imports
    ) {
        /**
         * Returns the ID of the file's package.
         *
         * @return module and package
         */
        public String packageId() {
            return module.isEmpty() ? packageName : module + ":" + packageName;
        }
    }

    /** Finds the package that an import refers to. */
    @FunctionalInterface
    protected interface ImportResolver {
        /**
         * Resolves one import.
         *
         * @param source file with the import
         * @param importedName imported name
         * @return ID of a package in the project, or empty if the import refers to something else
         */
        Optional<String> resolve(SourceFile source, String importedName);
    }

    /**
     * Reads the package and imports of a file.
     *
     * @param context scan context
     * @param file file to read
     * @param content content of the file
     * @return the file's imports, or empty if the file belongs to no package
     */
    protected abstract Optional<SourceFile> read(ScanContext context, Path file, String content);

    /**
     * Creates the resolver for the imports of a project.
     *
     * @param context scan context
     * @param files all files of the project
     * @return resolver for this scan
     */
    protected abstract ImportResolver createResolver(ScanContext context, List<SourceFile> files);

    /**
     * Returns the technology of the relationships.
     *
     * @return display name of the language
     */
    protected abstract String technology();

    @Override
    public int getPriority() {
        return PRIORITY;
    }

    @Override
    public ScanResult scan(ScanContext context) {
        modules.clear();
        Set<Path> paths = new TreeSet<>();
        getSupportedFilePatterns().forEach(pattern -> context.findFiles(pattern).forEach(paths::add));

        ScanStatistics.Builder statistics = new ScanStatistics.Builder().filesDiscovered(paths.size());
        List<SourceFile> files = new ArrayList<>();
        for (Path path : paths) {
            statistics.incrementFilesScanned();
            try {
                read(context, path, readFileContent(path)).ifPresent(files::add);
                statistics.incrementFilesParsedSuccessfully();
            } catch (IOException e) {
                log.warn("Could not read {}: {}", path, e.toString());
                statistics.incrementFilesFailed();
                statistics.addError("File read error", path.getFileName() + ": " + e.getMessage());
            }
        }

        ImportResolver resolver = createResolver(context, files);
        Map<String, Map<String, Set<String>>> targets = new TreeMap<>();
        for (SourceFile file : files) {
            for (String importedName : file.imports()) {
                resolver.resolve(file, importedName)
                    .filter(target -> !target.equals(file.packageId()))
                    .ifPresent(target -> targets.computeIfAbsent(file.packageId(), id -> new TreeMap<>())
                        .computeIfAbsent(target, id -> new TreeSet<>()).add(relativePath(context, file.path())));
            }
        }

        List<Relationship> relationships = targets.entrySet().stream()
            .flatMap(entry -> entry.getValue().entrySet().stream().map(target -> new Relationship(
                entry.getKey(), target.getKey(), RelationshipType.IMPORTS,
                PackageUse.describe(target.getValue()), technology())))
            .toList();
        log.info("Found {} package dependencies in {} files", relationships.size(), files.size());
        return buildSuccessResult(
            List.of(), List.of(), List.of(), List.of(), List.of(), relationships, List.of(), statistics.build());
    }

    /**
     * Returns the path of a file or directory inside the project, with forward slashes.
     *
     * @param context scan context
     * @param path file or directory
     * @return relative path, empty for the project itself
     */
    public static String relativePath(ScanContext context, Path path) {
        return join(context.rootPath().toAbsolutePath().normalize().relativize(path.toAbsolutePath().normalize()));
    }

    /**
     * Returns the segments of a path separated by forward slashes.
     *
     * @param path relative path
     * @return path that is the same on all operating systems
     */
    public static String join(Path path) {
        return Stream.iterate(0, index -> index < path.getNameCount(), index -> index + 1)
            .map(index -> path.getName(index).toString())
            .collect(Collectors.joining("/"));
    }

    /**
     * Finds the closest directory above a file that has a marker file, such as a {@code package.json}.
     *
     * @param context scan context
     * @param file source file
     * @param markers names of files that mark a module
     * @return the module's directory, or the project if there is no marker
     */
    protected Path findModule(ScanContext context, Path file, List<String> markers) {
        return modules.computeIfAbsent(file.getParent(), directory -> findMarkedDirectory(context, file, markers));
    }

    private static Path findMarkedDirectory(ScanContext context, Path file, List<String> markers) {
        for (Path directory : directoriesAbove(context, file)) {
            if (markers.stream().anyMatch(marker -> Files.isRegularFile(directory.resolve(marker)))) {
                return directory;
            }
        }
        return context.rootPath();
    }

    /**
     * Returns the directories from a file up to the project, starting with the file's own.
     *
     * @param context scan context
     * @param file source file
     * @return directories inside the project
     */
    public static List<Path> directoriesAbove(ScanContext context, Path file) {
        List<Path> directories = new ArrayList<>();
        Path directory = file.getParent();
        while (directory != null && directory.startsWith(context.rootPath())) {
            directories.add(directory);
            directory = directory.getParent();
        }
        return directories;
    }

    /**
     * Returns the package of a file in a language where directories are packages.
     *
     * <p>Files directly in the source root or in its top-level packages count as packages of their own. That is where
     * small projects keep their layers, such as {@code app/models.py} and {@code app/routes.py}.</p>
     *
     * @param module directory of the module
     * @param file source file
     * @param depth number of directories between the source root and the file
     * @param ownPackageDepth highest depth at which a file is a package of its own
     * @return path of the package inside the module
     */
    protected static String packageOf(Path module, Path file, int depth, int ownPackageDepth) {
        String path = join(module.relativize(depth <= ownPackageDepth ? file : file.getParent()));
        return depth <= ownPackageDepth ? path.replaceFirst("\\.[^./]+$", "") : path;
    }

    /**
     * Creates a resolver for languages where imports name a package or a type and not a file.
     *
     * <p>If several modules declare the same name, the importing file's own module is used. A name that only other
     * modules declare is ambiguous, so it is left out. An import of a type can also name one of its members. The
     * name of a package has to match completely, because a library can share the first part of it.</p>
     *
     * @param files all files of the project
     * @return resolver for package and type names
     */
    protected static ImportResolver byDeclaredName(List<SourceFile> files) {
        Map<String, Map<String, String>> packagesByName = new HashMap<>();
        Map<String, Map<String, String>> packagesByType = new HashMap<>();
        files.forEach(file -> {
            packagesByName.computeIfAbsent(file.packageName(), key -> new TreeMap<>())
                .putIfAbsent(file.module(), file.packageId());
            file.declares().forEach(name -> packagesByType.computeIfAbsent(name, key -> new TreeMap<>())
                .putIfAbsent(file.module(), file.packageId()));
        });
        return (source, importedName) -> {
            for (String name = importedName; !name.isEmpty(); name = name.substring(0, Math.max(0, name.lastIndexOf('.')))) {
                Map<String, String> candidates =
                    packagesByType.getOrDefault(name, name.equals(importedName) ? packagesByName.get(name) : null);
                if (candidates != null) {
                    return candidates.size() == 1
                        ? candidates.values().stream().findFirst()
                        : Optional.ofNullable(candidates.get(source.module()));
                }
            }
            return Optional.empty();
        };
    }
}
