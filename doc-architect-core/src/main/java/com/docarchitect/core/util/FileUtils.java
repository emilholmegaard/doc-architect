package com.docarchitect.core.util;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Utility class for file operations.
 */
public final class FileUtils {

    /**
     * Default glob patterns that identify test code, relative to a source root.
     */
    public static final List<String> DEFAULT_TEST_CODE_PATTERNS = List.of(
        "**/test/**", "**/tests/**", "**/__tests__/**",
        "**/src/*Test/**", "**/src/*-test/**",
        "**/*.Tests/**", "**/*.UnitTests/**", "**/*.IntegrationTests/**", "**/*.FunctionalTests/**",
        "**/?*Test.java", "**/?*Tests.java", "**/?*IT.java", "**/?*Test.kt", "**/?*Tests.kt",
        "**/?*Test.cs", "**/?*Tests.cs", "**/?*Test.php",
        "**/*_test.go", "**/*_test.py", "**/test_*.py", "**/conftest.py",
        "**/*_spec.rb", "**/*_test.rb",
        "**/*.test.{js,jsx,ts,tsx}", "**/*.spec.{js,jsx,ts,tsx}"
    );

    private static final Predicate<Path> DEFAULT_TEST_CODE_MATCHER = anyGlobMatcher(DEFAULT_TEST_CODE_PATTERNS);

    /** Directories that never contain a project's own source code. */
    private static final Set<String> IGNORED_DIRECTORIES = Set.of(
        ".git", ".gradle", ".idea", "node_modules", "target", "venv", ".venv", "__pycache__"
    );

    private FileUtils() {
        // Utility class
    }

    /**
     * Creates a matcher for a glob pattern where a double-star directory segment also matches
     * zero directories.
     *
     * <p>Java's own glob syntax requires at least one directory for that segment, so a build file
     * in the project root would never match.
     *
     * @param globPattern glob pattern
     * @return matcher for paths relative to the source root
     */
    public static Predicate<Path> globMatcher(String globPattern) {
        Set<String> variants = new LinkedHashSet<>();
        addGlobVariants(globPattern, variants);
        List<PathMatcher> matchers = variants.stream()
            .map(variant -> FileSystems.getDefault().getPathMatcher("glob:" + variant))
            .toList();
        return path -> matchers.stream().anyMatch(matcher -> matcher.matches(path));
    }

    private static void addGlobVariants(String pattern, Set<String> variants) {
        if (!variants.add(pattern)) {
            return;
        }
        if (pattern.startsWith("**/")) {
            addGlobVariants(pattern.substring(3), variants);
        }
        int index = pattern.indexOf("/**/");
        while (index >= 0) {
            addGlobVariants(pattern.substring(0, index) + pattern.substring(index + 3), variants);
            index = pattern.indexOf("/**/", index + 1);
        }
    }

    private static Predicate<Path> anyGlobMatcher(List<String> patterns) {
        List<Predicate<Path>> matchers = patterns.stream().map(FileUtils::globMatcher).toList();
        return path -> matchers.stream().anyMatch(matcher -> matcher.test(path));
    }

    /**
     * Checks whether a file is test code according to {@link #DEFAULT_TEST_CODE_PATTERNS}.
     *
     * @param relativePath path relative to the source root
     * @return true if the file is test code
     */
    public static boolean isTestFile(Path relativePath) {
        return DEFAULT_TEST_CODE_MATCHER.test(relativePath);
    }

    /**
     * Checks whether a file is test code according to the given patterns.
     *
     * @param relativePath path relative to the source root
     * @param patterns glob patterns for test code; null or empty means the default patterns
     * @return true if the file is test code
     */
    public static boolean isTestFile(Path relativePath, List<String> patterns) {
        if (patterns == null || patterns.isEmpty()) {
            return isTestFile(relativePath);
        }
        return anyGlobMatcher(patterns).test(relativePath);
    }

    /**
     * Lists all regular files below a directory, skipping dependency, build and tool directories.
     *
     * @param rootPath directory to search
     * @return files in a stable order
     * @throws IOException if directory traversal fails
     */
    public static List<Path> listSourceFiles(Path rootPath) throws IOException {
        List<Path> files = new ArrayList<>();
        Files.walkFileTree(rootPath, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                boolean ignored = !dir.equals(rootPath) && dir.getFileName() != null
                    && IGNORED_DIRECTORIES.contains(dir.getFileName().toString());
                return ignored ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isRegularFile()) {
                    files.add(file);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        });
        Collections.sort(files);
        return files;
    }

    /**
     * Finds files matching a glob pattern starting from a root directory.
     *
     * <p>Example patterns: pom.xml files, Java files, Kotlin files in src/main.
     *
     * @param rootPath root directory to search from
     * @param globPattern glob pattern
     * @return list of matching paths
     * @throws IOException if directory traversal fails
     */
    public static List<Path> findFiles(Path rootPath, String globPattern) throws IOException {
        Predicate<Path> matcher = globMatcher(globPattern);

        try (Stream<Path> paths = Files.walk(rootPath)) {
            return paths
                .filter(Files::isRegularFile)
                .filter(path -> {
                    Path relativePath = rootPath.relativize(path);
                    return matcher.test(relativePath);
                })
                .toList();
        }
    }

    /**
     * Finds files matching a glob pattern in multiple root directories.
     *
     * @param rootPaths root directories to search from
     * @param globPattern glob pattern
     * @return list of matching paths
     * @throws IOException if directory traversal fails
     */
    public static List<Path> findFiles(List<Path> rootPaths, String globPattern) throws IOException {
        return rootPaths.stream()
            .flatMap(rootPath -> {
                try {
                    return findFiles(rootPath, globPattern).stream();
                } catch (IOException e) {
                    return Stream.empty();
                }
            })
            .toList();
    }

    /**
     * Reads a file as a string.
     *
     * @param path path to file
     * @return file content as string
     * @throws IOException if reading fails
     */
    public static String readString(Path path) throws IOException {
        return Files.readString(path);
    }

    /**
     * Reads all lines from a file.
     *
     * @param path path to file
     * @return list of lines
     * @throws IOException if reading fails
     */
    public static List<String> readLines(Path path) throws IOException {
        return Files.readAllLines(path);
    }

    /**
     * Checks if a file exists.
     *
     * @param path path to check
     * @return true if file exists
     */
    public static boolean exists(Path path) {
        return Files.exists(path);
    }

    /**
     * Checks if a path is a directory.
     *
     * @param path path to check
     * @return true if path is a directory
     */
    public static boolean isDirectory(Path path) {
        return Files.isDirectory(path);
    }

    /**
     * Gets the file extension.
     *
     * @param path file path
     * @return file extension without dot, or empty string if no extension
     */
    public static String getExtension(Path path) {
        String fileName = path.getFileName().toString();
        int lastDot = fileName.lastIndexOf('.');
        return lastDot > 0 ? fileName.substring(lastDot + 1) : "";
    }
}
