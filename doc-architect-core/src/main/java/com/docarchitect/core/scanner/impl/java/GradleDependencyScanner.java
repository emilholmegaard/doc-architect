package com.docarchitect.core.scanner.impl.java;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Scanner;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.Dependency;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractRegexScanner;
import com.docarchitect.core.util.IdGenerator;
import com.docarchitect.core.util.Technologies;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.dataformat.toml.TomlMapper;

/**
 * Scanner for Gradle dependency declarations in build.gradle and build.gradle.kts files.
 *
 * <p>This scanner uses regex patterns to extract dependency information from both Groovy DSL
 * (build.gradle) and Kotlin DSL (build.gradle.kts) build files.
 *
 * <p><b>Parsing Strategy:</b>
 * <ol>
 *   <li>Locate build.gradle and build.gradle.kts files using pattern matching</li>
 *   <li>Extract dependencies using regex patterns for three notation styles</li>
 *   <li>Create Dependency records for each Gradle dependency</li>
 * </ol>
 *
 * <p><b>Supported Dependency Notations:</b>
 * <ul>
 *   <li><b>String notation:</b> {@code implementation 'org.springframework:spring-core:5.3.0'}</li>
 *   <li><b>Kotlin function:</b> {@code implementation("org.springframework:spring-core:5.3.0")}</li>
 *   <li><b>Map notation:</b> {@code implementation group: 'org.springframework', name: 'spring-core', version: '5.3.0'}</li>
 * </ul>
 *
 * <p><b>Supported Configurations:</b>
 * implementation, api, compileOnly, runtimeOnly, testImplementation, testRuntimeOnly, etc.
 *
 * <p><b>Usage Example:</b>
 * <pre>{@code
 * Scanner scanner = new GradleDependencyScanner();
 * ScanContext context = new ScanContext(
 *     projectRoot,
 *     List.of(projectRoot),
 *     Map.of(),
 *     Map.of(),
 *     Map.of()
 * );
 * ScanResult result = scanner.scan(context);
 * List<Dependency> dependencies = result.dependencies();
 * }</pre>
 *
 * @see Scanner
 * @see Dependency
 * @since 1.0.0
 */
public class GradleDependencyScanner extends AbstractRegexScanner {

    private static final String SCANNER_ID = "gradle-dependencies";
    private static final String DISPLAY_NAME = "Gradle Dependency Scanner";
    private static final int PRIORITY = 10;

    private static final String BUILD_GRADLE_GROOVY_PATTERN = "**/build.gradle";
    private static final String BUILD_GRADLE_KTS_PATTERN = "**/build.gradle.kts";
    private static final String DSL_KOTLIN = "kotlin";
    private static final String DSL_GROOVY = "groovy";
    private static final String COMPONENT_TECHNOLOGY = "gradle";
    private static final String COMPONENT_DESCRIPTION_PREFIX = "Gradle project: ";
    private static final String BUILD_FILE_METADATA_KEY = "buildFile";
    private static final String DSL_METADATA_KEY = "dsl";

    private static final String CONFIG_IMPLEMENTATION = "implementation";
    private static final String CONFIG_API = "api";
    private static final String CONFIG_COMPILE_ONLY = "compileOnly";
    private static final String CONFIG_RUNTIME_ONLY = "runtimeOnly";
    private static final String CONFIG_TEST_IMPLEMENTATION = "testImplementation";
    private static final String CONFIG_TEST_RUNTIME_ONLY = "testRuntimeOnly";
    private static final String CONFIG_ANNOTATION_PROCESSOR = "annotationProcessor";

    private static final String CONFIGURATIONS_REGEX = String.join("|",
        CONFIG_IMPLEMENTATION,
        CONFIG_API,
        CONFIG_COMPILE_ONLY,
        CONFIG_RUNTIME_ONLY,
        CONFIG_TEST_IMPLEMENTATION,
        CONFIG_TEST_RUNTIME_ONLY,
        CONFIG_ANNOTATION_PROCESSOR
    );

    private static final String STRING_NOTATION_PATTERN = "(%s)\\s*[\"']([^:\"']+):([^:\"']+)(?::([^\"']+))?[\"']";
    private static final String KOTLIN_NOTATION_PATTERN = "(%s)\\s*\\(\\s*[\"']([^:\"']+):([^:\"']+)(?::([^\"']+))?[\"']\\s*\\)";
    private static final String MAP_NOTATION_PATTERN = "(%s)\\s+group:\\s*[\"']([^\"']+)[\"']\\s*,\\s*name:\\s*[\"']([^\"']+)[\"']\\s*,\\s*version:\\s*[\"']([^\"']+)[\"']";

    private static final Pattern STRING_NOTATION = Pattern.compile(String.format(STRING_NOTATION_PATTERN, CONFIGURATIONS_REGEX));
    private static final Pattern KOTLIN_NOTATION = Pattern.compile(String.format(KOTLIN_NOTATION_PATTERN, CONFIGURATIONS_REGEX));
    private static final Pattern MAP_NOTATION = Pattern.compile(String.format(MAP_NOTATION_PATTERN, CONFIGURATIONS_REGEX));

    private static final TomlMapper TOML_MAPPER = new TomlMapper();

    /** Matches {@code implementation(project(":libs:core"))} and captures the last part of the path. */
    private static final Pattern PROJECT_DEPENDENCY = Pattern.compile(
        "\\b(" + CONFIGURATIONS_REGEX + ")\\s*\\(?\\s*project\\s*\\(\\s*(?:path\\s*[:=]\\s*)?[\"'](?:[^\"']*:)?([^:\"']+)[\"']");

    /** Matches {@code implementation(libs.spring.web)}. */
    private static final Pattern CATALOG_NOTATION = Pattern.compile(
        "\\b(" + CONFIGURATIONS_REGEX + ")\\s*\\(?\\s*libs\\.([\\w.]+)");

    private static final String SCOPE_COMPILE = "compile";
    private static final String SCOPE_PROVIDED = "provided";
    private static final String SCOPE_RUNTIME = "runtime";
    private static final String SCOPE_TEST = "test";

    @Override
    public String getId() {
        return SCANNER_ID;
    }

    @Override
    public String getDisplayName() {
        return DISPLAY_NAME;
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.JAVA, Technologies.KOTLIN, Technologies.GROOVY, Technologies.SCALA);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of(BUILD_GRADLE_GROOVY_PATTERN, BUILD_GRADLE_KTS_PATTERN);
    }

    @Override
    public int getPriority() {
        return PRIORITY;
    }

    @Override
    public boolean appliesTo(ScanContext context) {
        return hasAnyFiles(context, BUILD_GRADLE_GROOVY_PATTERN, BUILD_GRADLE_KTS_PATTERN);
    }

    @Override
    public ScanResult scan(ScanContext context) {
        log.info("Scanning Gradle dependencies in: {}", context.rootPath());

        List<Dependency> dependencies = new ArrayList<>();
        List<Component> components = new ArrayList<>();
        List<Relationship> relationships = new ArrayList<>();

        // Find all build.gradle and build.gradle.kts files
        Set<Path> gradleFiles = new LinkedHashSet<>();
        gradleFiles.addAll(context.findFiles(BUILD_GRADLE_GROOVY_PATTERN).toList());
        gradleFiles.addAll(context.findFiles(BUILD_GRADLE_KTS_PATTERN).toList());

        if (gradleFiles.isEmpty()) {
            log.warn("No build.gradle or build.gradle.kts files found in project");
            return emptyResult();
        }

        Map<String, List<String[]>> catalog = new HashMap<>();
        for (Path catalogFile : context.findFiles("**/libs.versions.toml").toList()) {
            try {
                catalog.putAll(readCatalog(catalogFile));
            } catch (IOException e) {
                log.warn("Failed to parse version catalog: {} - {}", catalogFile, e.getMessage());
            }
        }

        for (Path gradleFile : gradleFiles) {
            try {
                parseBuildFile(gradleFile, dependencies, components, relationships, catalog);
            } catch (Exception e) {
                log.error("Failed to parse Gradle build file: {}", gradleFile, e);
                return failedResult(List.of("Failed to parse Gradle build file: " + gradleFile + " - " + e.getMessage()));
            }
        }

        log.info("Found {} Gradle dependencies across {} build files", dependencies.size(), gradleFiles.size());

        return buildSuccessResult(
            components,
            dependencies,
            List.of(), // No API endpoints
            List.of(), // No message flows
            List.of(), // No data entities
            relationships,
            List.of()  // No warnings
        );
    }

    /**
     * Reads the libraries and bundles in a Gradle version catalog.
     *
     * @return group, name and version (may be null) of the libraries behind each alias
     */
    private Map<String, List<String[]>> readCatalog(Path file) throws IOException {
        JsonNode root = TOML_MAPPER.readTree(readFileContent(file));
        JsonNode versions = root.path("versions");
        Map<String, List<String[]>> catalog = new HashMap<>();
        root.path("libraries").properties().forEach(entry -> {
            JsonNode library = entry.getValue();
            String[] module = (library.isTextual() ? library.asText() : library.has("module")
                ? library.get("module").asText()
                : library.path("group").asText() + ":" + library.path("name").asText()).split(":");
            if (module.length < 2) {
                return;
            }
            JsonNode version = library.path("version");
            if (version.has("ref")) {
                version = versions.path(version.get("ref").asText());
            }
            String versionText = module.length > 2 ? module[2] : version.isTextual() ? version.asText() : null;
            catalog.put(toAccessor(entry.getKey()), List.<String[]>of(new String[] {module[0], module[1], versionText}));
        });
        root.path("bundles").properties().forEach(entry -> {
            List<String[]> libraries = new ArrayList<>();
            entry.getValue().forEach(alias ->
                libraries.addAll(catalog.getOrDefault(toAccessor(alias.asText()), List.of())));
            catalog.put("bundles." + toAccessor(entry.getKey()), libraries);
        });
        return catalog;
    }

    private static String toAccessor(String alias) {
        return alias.replace('-', '.').replace('_', '.');
    }

    private void extractCatalogDependencies(String content, Map<String, List<String[]>> catalog,
                                            List<Dependency> dependencies, String projectName) {
        Matcher matcher = CATALOG_NOTATION.matcher(content);
        while (matcher.find()) {
            String scope = mapConfigurationToScope(matcher.group(1));
            catalog.getOrDefault(matcher.group(2), List.of()).forEach(library ->
                dependencies.add(new Dependency(projectName, library[0], library[1], library[2], scope, true)));
        }
    }

    /**
     * Parses a single build.gradle or build.gradle.kts file and extracts dependencies.
     *
     * @param buildFile path to build.gradle or build.gradle.kts
     * @param dependencies list to add discovered dependencies
     * @param components list to add discovered components
     * @throws IOException if file cannot be read
     */
    private void parseBuildFile(Path buildFile, List<Dependency> dependencies, List<Component> components,
                                List<Relationship> relationships, Map<String, List<String[]>> catalog) throws IOException {
        String content = readFileContent(buildFile);
        String fileName = buildFile.getFileName().toString();
        boolean isKotlinDsl = fileName.endsWith(".kts");

        // Try to extract project name from settings or directory
        String projectName = buildFile.getParent().getFileName().toString();

        // Create component for this Gradle project
        Component component = new Component(
            IdGenerator.generate(COMPONENT_TECHNOLOGY, projectName),
            projectName,
            ComponentType.SERVICE,
            COMPONENT_DESCRIPTION_PREFIX + projectName,
            COMPONENT_TECHNOLOGY,
            buildFile.getParent().toString(),
            Map.of(
                BUILD_FILE_METADATA_KEY, fileName,
                DSL_METADATA_KEY, isKotlinDsl ? DSL_KOTLIN : DSL_GROOVY
            )
        );
        components.add(component);

        // Extract dependencies using all three patterns
        extractDependencies(content, STRING_NOTATION, dependencies, projectName);
        extractDependencies(content, KOTLIN_NOTATION, dependencies, projectName);
        extractDependencies(content, MAP_NOTATION, dependencies, projectName);

        extractCatalogDependencies(content, catalog, dependencies, projectName);

        Matcher projects = PROJECT_DEPENDENCY.matcher(content);
        while (projects.find()) {
            String scope = mapConfigurationToScope(projects.group(1));
            if (!SCOPE_TEST.equals(scope)) {
                relationships.add(new Relationship(projectName, projects.group(2), RelationshipType.DEPENDS_ON,
                    "Project dependency", null));
            }
        }
    }

    /**
     * Extracts dependencies from build file content using a regex pattern.
     *
     * @param content build file content
     * @param pattern regex pattern to match dependencies
     * @param dependencies list to add discovered dependencies
     * @param sourceComponentId source component identifier
     */
    private void extractDependencies(String content, Pattern pattern, List<Dependency> dependencies, String sourceComponentId) {
        Matcher matcher = pattern.matcher(content);

        while (matcher.find()) {
            String configuration = matcher.group(1); // implementation, api, etc.
            String groupId = matcher.group(2);
            String artifactId = matcher.group(3);
            String version = matcher.group(4);

            // Map Gradle configuration to Maven scope equivalent
            String scope = mapConfigurationToScope(configuration);

            Dependency dependency = new Dependency(
                sourceComponentId,
                groupId,
                artifactId,
                version,
                scope,
                true // All build.gradle dependencies are direct dependencies
            );
            dependencies.add(dependency);

            log.debug("Found Gradle dependency: {}:{}:{} ({})", groupId, artifactId, version, configuration);
        }
    }

    /**
     * Maps Gradle configuration to Maven scope equivalent.
     *
     * @param configuration Gradle configuration (implementation, api, etc.)
     * @return Maven scope (compile, runtime, test, etc.)
     */
    private String mapConfigurationToScope(String configuration) {
        return switch (configuration) {
            case CONFIG_IMPLEMENTATION, CONFIG_API -> SCOPE_COMPILE;
            case CONFIG_COMPILE_ONLY, CONFIG_ANNOTATION_PROCESSOR -> SCOPE_PROVIDED;
            case CONFIG_RUNTIME_ONLY -> SCOPE_RUNTIME;
            case CONFIG_TEST_IMPLEMENTATION, CONFIG_TEST_RUNTIME_ONLY -> SCOPE_TEST;
            default -> SCOPE_COMPILE;
        };
    }
}
