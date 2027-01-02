package com.docarchitect.core.scanner;

import com.docarchitect.core.util.FileUtils;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Context provided to scanners during execution.
 *
 * <p>Contains project information, access to files, and results from previous scanners.
 *
 * @param rootPath project root directory
 * @param sourcePaths directories containing source code
 * @param configuration scanner-specific configuration
 * @param settings global settings from docarchitect.yaml
 * @param previousResults results from scanners that ran before this one (keyed by scanner ID)
 * @param fileLists lists of files that several contexts share, because searching a large project again for each pattern is
 *     slow; null to search every time
 */
public record ScanContext(
    Path rootPath,
    List<Path> sourcePaths,
    Map<String, Object> configuration,
    Map<String, String> settings,
    Map<String, ScanResult> previousResults,
    Map<String, List<Path>> fileLists
) {
    /** Setting that includes test code in scans when "true". Test code is skipped by default. */
    public static final String SETTING_INCLUDE_TEST_CODE = "includeTestCode";

    /** Configuration key for a list of glob patterns that replace the default test code patterns. */
    public static final String CONFIG_TEST_CODE_PATTERNS = "testCodePatterns";

    /**
     * Compact constructor with validation.
     */
    public ScanContext {
        Objects.requireNonNull(rootPath, "rootPath must not be null");
        if (sourcePaths == null || sourcePaths.isEmpty()) {
            sourcePaths = List.of(rootPath);
        }
        if (configuration == null) {
            configuration = Map.of();
        }
        if (settings == null) {
            settings = Map.of();
        }
        if (previousResults == null) {
            previousResults = Map.of();
        }
    }

    /**
     * Creates a context that searches the project every time.
     *
     * @param rootPath project root directory
     * @param sourcePaths directories containing source code
     * @param configuration scanner-specific configuration
     * @param settings global settings from docarchitect.yaml
     * @param previousResults results from scanners that ran before this one (keyed by scanner ID)
     */
    public ScanContext(
        Path rootPath, List<Path> sourcePaths, Map<String, Object> configuration, Map<String, String> settings,
        Map<String, ScanResult> previousResults
    ) {
        this(rootPath, sourcePaths, configuration, settings, previousResults, null);
    }

    /**
     * Finds files matching the given glob pattern.
     *
     * <p>Example patterns: pom.xml files, Java files, Kotlin files in src/main.
     *
     * @param pattern glob pattern
     * @return stream of matching file paths
     */
    public Stream<Path> findFiles(String pattern) {
        Predicate<Path> matcher = FileUtils.globMatcher(pattern);
        return sourcePaths.stream()
            .flatMap(sourcePath -> files(sourcePath).stream().filter(path -> matcher.test(sourcePath.relativize(path))))
            .distinct();
    }

    private List<Path> files(Path sourcePath) {
        boolean includeTestCode = Boolean.parseBoolean(settings.get(SETTING_INCLUDE_TEST_CODE));
        List<String> testCodePatterns = getConfig(CONFIG_TEST_CODE_PATTERNS);
        if (fileLists == null) {
            return listFiles(sourcePath, includeTestCode, testCodePatterns);
        }
        return fileLists.computeIfAbsent(sourcePath + "|" + includeTestCode + "|" + testCodePatterns,
            key -> listFiles(sourcePath, includeTestCode, testCodePatterns));
    }

    private static List<Path> listFiles(Path sourcePath, boolean includeTestCode, List<String> testCodePatterns) {
        try {
            return FileUtils.listSourceFiles(sourcePath).stream()
                .filter(path -> includeTestCode || !FileUtils.isTestFile(sourcePath.relativize(path), testCodePatterns))
                .toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /**
     * Gets a configuration value for the current scanner.
     *
     * @param key configuration key
     * @param <T> expected type
     * @return configuration value or null if not found
     */
    @SuppressWarnings("unchecked")
    public <T> T getConfig(String key) {
        return (T) configuration.get(key);
    }

    /**
     * Gets a configuration value with a default.
     *
     * @param key configuration key
     * @param defaultValue default value if key not found
     * @param <T> expected type
     * @return configuration value or default
     */
    @SuppressWarnings("unchecked")
    public <T> T getConfigOrDefault(String key, T defaultValue) {
        T value = (T) configuration.get(key);
        return value != null ? value : defaultValue;
    }

    /**
     * Gets a global setting value.
     *
     * @param key setting key
     * @return setting value or null if not found
     */
    public String getSetting(String key) {
        return settings.get(key);
    }

    /**
     * Gets a global setting with a default.
     *
     * @param key setting key
     * @param defaultValue default value if key not found
     * @return setting value or default
     */
    public String getSettingOrDefault(String key, String defaultValue) {
        return settings.getOrDefault(key, defaultValue);
    }
}
