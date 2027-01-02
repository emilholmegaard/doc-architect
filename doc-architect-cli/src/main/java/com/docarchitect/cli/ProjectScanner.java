package com.docarchitect.cli;

import com.docarchitect.core.config.ConfigLoader;
import com.docarchitect.core.config.ProjectConfig;
import com.docarchitect.core.model.*;
import com.docarchitect.core.scanner.ComponentReferences;
import com.docarchitect.core.scanner.InternalDependencies;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.Scanner;
import com.docarchitect.core.scanner.ServiceDirectories;
import com.docarchitect.core.scanner.deployment.DeploymentBuilder;
import com.docarchitect.core.util.CodeStructure;
import com.docarchitect.core.util.LibraryUses;
import com.docarchitect.core.util.TableMerger;
import com.docarchitect.core.util.TableReferences;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Runs the scanners on a project and combines their results into one architecture model.
 */
final class ProjectScanner {

    /** Scanners that read how the database is created. */
    private static final Set<String> SQL_SCANNERS = Set.of("sql-migration", "laravel-migration", "liquibase", "knex-migration", "alembic-migration");

    static final String DEFAULT_CONFIG_FILE = "docarchitect.yaml";

    private static final Logger log = LoggerFactory.getLogger(ProjectScanner.class);

    private static final String GIT_DIRECTORY = ".git";
    private static final int MAX_CHECKOUT_DEPTH = 2;

    private final Path projectPath;
    private final PrintStream progress;
    /** Files of the project, so that it is only searched once. */
    private final Map<String, List<Path>> fileLists = new HashMap<>();
    private final List<String> failures = new ArrayList<>();

    /**
     * Creates a scanner for one project.
     *
     * @param projectPath project directory
     * @param progress stream for progress messages
     */
    ProjectScanner(Path projectPath, PrintStream progress) {
        this.projectPath = projectPath.toAbsolutePath().normalize();
        this.progress = progress;
    }

    /**
     * Loads the project's configuration.
     *
     * @param configPath configuration file relative to the project or the working directory;
     *                   null means the project's docarchitect.yaml, if there is one
     * @return the configuration
     * @throws IOException if the file is missing or invalid
     */
    ProjectConfig loadConfig(Path configPath) throws IOException {
        Path file = projectPath.resolve(configPath != null ? configPath : Path.of(DEFAULT_CONFIG_FILE));
        if (!Files.exists(file)) {
            if (configPath == null) {
                log.info("No {} in the project, using defaults", DEFAULT_CONFIG_FILE);
                return ProjectConfig.defaults();
            }
            if (!Files.exists(configPath)) {
                throw new IOException("Configuration file not found: " + configPath);
            }
            file = configPath;
        }
        ProjectConfig config = ConfigLoader.parse(file);
        return config != null ? config : ProjectConfig.defaults();
    }

    /**
     * Scans the project.
     *
     * @param config project configuration
     * @return the architecture model
     */
    ArchitectureModel scan(ProjectConfig config) {
        if (!Files.isDirectory(projectPath)) {
            throw new IllegalArgumentException("Project directory not found: " + projectPath);
        }
        List<Scanner> scanners = discoverScanners();
        progress.println("✓ Discovered " + scanners.size() + " scanners");
        Map<String, ScanResult> results = executeScanners(scanners, config);
        progress.println("✓ Executed " + results.size() + " scanners");
        return aggregateResults(results, config, scanners);
    }

    /**
     * Scans the project, and fails if a scanner fails. Findings that are missing because of that
     * would look like removed architecture in a comparison.
     *
     * @param config project configuration
     * @return the complete architecture model
     */
    ArchitectureModel scanCompletely(ProjectConfig config) {
        ArchitectureModel model = scan(config);
        if (!failures.isEmpty()) {
            throw new IllegalStateException("the scan is incomplete. " + String.join(". ", failures));
        }
        return model;
    }

    /**
     * Returns why scanners failed in the last scan. The model has none of the findings of those scanners.
     *
     * @return scanner IDs with their error messages; empty if all scanners succeeded
     */
    List<String> failures() {
        return List.copyOf(failures);
    }

    /**
     * Discovers all available scanners via SPI, in execution order.
     */
    static List<Scanner> discoverScanners() {
        log.debug("Discovering scanners via ServiceLoader");
        ServiceLoader<Scanner> loader = ServiceLoader.load(Scanner.class);
        List<Scanner> scanners = new ArrayList<>();
        loader.forEach(scanners::add);

        // Lower values run first, so later scanners can use earlier results
        scanners.sort((a, b) -> Integer.compare(a.getPriority(), b.getPriority()));

        log.info("Discovered {} scanners", scanners.size());
        if (log.isDebugEnabled()) {
            scanners.forEach(s -> log.debug("  - {} ({})", s.getId(), s.getDisplayName()));
        }
        return scanners;
    }

    /**
     * Executes scanners that are enabled and apply to the project.
     *
     * <p>Supports three scanner selection modes:</p>
     * <ul>
     *   <li><b>AUTO</b> - All scanners run, self-filtering via applicability strategies (zero config)</li>
     *   <li><b>GROUPS</b> - Filter by technology groups, then self-filter via applicability</li>
     *   <li><b>EXPLICIT</b> - Explicitly list scanner IDs (legacy mode)</li>
     * </ul>
     *
     * @param scanners discovered scanners
     * @param config project configuration
     * @return scan results by scanner ID
     */
    private Map<String, ScanResult> executeScanners(List<Scanner> scanners, ProjectConfig config) {
        log.debug("Executing scanners on project: {}", projectPath);

        // Determine scanner selection mode
        ProjectConfig.ScannerMode mode = config.scanners() != null
            ? config.scanners().getEffectiveMode()
            : ProjectConfig.ScannerMode.AUTO;

        log.info("Scanner selection mode: {}", mode);
        progress.println("Scanner mode: " + mode);

        // Validate config and warn about unknown scanner IDs (EXPLICIT mode only)
        if (mode == ProjectConfig.ScannerMode.EXPLICIT) {
            validateScannerConfig(scanners, config);
        }

        Map<String, ScanResult> results = new LinkedHashMap<>();
        
        int disabledByConfigCount = 0;
        int notApplicableCount = 0;

        for (Scanner scanner : scanners) {
            try {
                // Step 1: Check if scanner passes mode-based filtering
                boolean enabledByMode = isScannerEnabledByMode(scanner.getId(), mode, config);
                if (!enabledByMode) {
                    log.debug("Scanner {} disabled by {} mode", scanner.getId(), mode);
                    disabledByConfigCount++;
                    continue;
                }

                ScanContext context = createScanContext(config, scanner.getId(), results);

                // Step 2: Check if scanner applies to this project (applicability strategy)
                boolean applies = scanner.appliesTo(context);
                if (applies) {
                    log.info("Running scanner: {} ({})", scanner.getDisplayName(), scanner.getId());
                    progress.println("  → " + scanner.getDisplayName());

                    ScanResult result = scanner.scan(context);
                    results.put(scanner.getId(), result);

                    if (result.hasFindings()) {
                        log.debug("Scanner {} found: {} components, {} dependencies, {} endpoints, {} entities",
                            scanner.getId(),
                            result.components().size(),
                            result.dependencies().size(),
                            result.apiEndpoints().size(),
                            result.dataEntities().size());
                    }
                } else {
                    log.debug("Scanner {} does not apply to this project (applicability check failed)", scanner.getId());
                    if (log.isTraceEnabled()) {
                        log.trace("Scanner {} applicability details:", scanner.getId());
                        log.trace("  - Supported file patterns: {}", scanner.getSupportedFilePatterns());
                        log.trace("  - Has applicability strategy: {}", scanner.getApplicabilityStrategy() != null);
                        log.trace("  - Previous scan results available: {}", !context.previousResults().isEmpty());
                    }
                    notApplicableCount++;
                }
            } catch (Exception e) {
                log.error("Scanner {} failed: {}", scanner.getId(), e.getMessage(), e);
                results.put(scanner.getId(), ScanResult.failed(scanner.getId(), List.of(String.valueOf(e.getMessage()))));
            }
        }
        results.forEach((id, result) -> {
            if (!result.success()) {
                failures.add(id + ": " + String.join("; ", result.errors()));
            }
        });

        log.info("Scanner execution summary: {} executed, {} disabled by config, {} not applicable",
            results.size(), disabledByConfigCount, notApplicableCount);

        // Warn if no scanners executed
        if (results.isEmpty()) {
            System.err.println();
            System.err.println("⚠ WARNING: 0 scanners executed!");
            System.err.println("  Possible causes:");
            if (mode == ProjectConfig.ScannerMode.EXPLICIT) {
                System.err.println("  - Scanner IDs in config don't match available scanners");
            } else if (mode == ProjectConfig.ScannerMode.GROUPS) {
                System.err.println("  - No scanners match the configured groups");
            }
            System.err.println("  - No files match scanner patterns (applicability check)");
            System.err.println("  - All scanners failed");
            System.err.println();
            System.err.println("  Available scanner IDs:");
            scanners.forEach(s -> System.err.println("    - " + s.getId()));
            System.err.println();
        }

        return results;
    }

    /**
     * Checks if a scanner is enabled based on the current mode.
     *
     * @param scannerId scanner ID to check
     * @param mode scanner selection mode
     * @param config project configuration
     * @return true if scanner passes mode-based filtering
     */
    private boolean isScannerEnabledByMode(String scannerId, ProjectConfig.ScannerMode mode, ProjectConfig config) {
        return switch (mode) {
            case AUTO -> true;  // All scanners enabled, self-filter via applicability

            case GROUPS -> {
                // Check if scanner is in any of the configured groups
                List<String> groups = config.scanners() != null && config.scanners().groups() != null
                    ? config.scanners().groups()
                    : List.of();
                yield groups.isEmpty() || com.docarchitect.core.config.ScannerGroups.isInGroups(scannerId, groups);
            }

            case EXPLICIT -> {
                // Check if scanner is in the enabled list (backward compatible)
                if (config.scanners() == null) {
                    yield true;  // No config = all enabled
                }
                yield config.scanners().isEnabled(scannerId);
            }
        };
    }

    /**
     * Validates scanner configuration and warns about unknown IDs.
     *
     * @param scanners discovered scanners
     * @param config project configuration
     */
    private void validateScannerConfig(List<Scanner> scanners, ProjectConfig config) {
        if (config.scanners() == null || config.scanners().enabled() == null || config.scanners().enabled().isEmpty()) {
            return; // No filtering configured
        }

        Set<String> availableIds = scanners.stream()
            .map(Scanner::getId)
            .collect(java.util.stream.Collectors.toSet());

        List<String> unknownIds = config.scanners().enabled().stream()
            .filter(id -> !availableIds.contains(id))
            .toList();

        if (!unknownIds.isEmpty()) {
            log.warn("Unknown scanner IDs in configuration: {}", unknownIds);
            System.err.println("⚠ WARNING: Unknown scanner IDs in configuration:");
            unknownIds.forEach(id -> System.err.println("    - " + id));
            System.err.println();
            System.err.println("  Available scanner IDs:");
            availableIds.forEach(id -> System.err.println("    - " + id));
            System.err.println();
        }
    }

    /**
     * Creates the context for one scanner.
     *
     * <p>Settings directly under {@code scanners.config} apply to all scanners. Settings under a
     * scanner ID apply to that scanner and take precedence.
     */
    private ScanContext createScanContext(
        ProjectConfig config, String scannerId, Map<String, ScanResult> previousResults
    ) {
        Map<String, Object> configuration = new HashMap<>();
        Map<String, String> settings = new HashMap<>();
        ProjectConfig.ScannerConfig scannerConfig = config.scanners();
        if (scannerConfig != null) {
            if (scannerConfig.config() != null) {
                configuration.putAll(scannerConfig.config());
                if (scannerId != null && scannerConfig.config().get(scannerId) instanceof Map<?, ?> own) {
                    own.forEach((key, value) -> configuration.put(String.valueOf(key), value));
                }
            }
            if (scannerConfig.testCodePatterns() != null) {
                configuration.put(ScanContext.CONFIG_TEST_CODE_PATTERNS, scannerConfig.testCodePatterns());
            }
            settings.put(ScanContext.SETTING_INCLUDE_TEST_CODE,
                String.valueOf(Boolean.TRUE.equals(scannerConfig.includeTestCode())));
        }
        return new ScanContext(projectPath, sourcePaths(config), configuration, settings, previousResults, fileLists);
    }

    /**
     * Returns the directories to scan: the configured repositories, or the project itself.
     */
    List<Path> sourcePaths(ProjectConfig config) {
        if (config.repositories() == null) {
            return List.of(projectPath);
        }
        return config.repositories().stream().map(repository -> {
            Path path = projectPath.resolve(repository.path() != null ? repository.path() : ".").normalize();
            if (!Files.isDirectory(path)) {
                throw new IllegalArgumentException("Repository directory not found: " + path);
            }
            return path;
        }).toList();
    }

    private String projectName(ProjectConfig config) {
        if (config.project() != null && config.project().name() != null
            && !config.project().equals(ProjectConfig.defaults().project())) {
            return config.project().name();
        }
        return projectPath.getFileName() != null ? projectPath.getFileName().toString() : "project";
    }

    private String projectVersion(ProjectConfig config) {
        return config.project() != null && config.project().version() != null ? config.project().version() : "1.0.0";
    }

    /** Finds the repositories in a directory that isn't a repository itself, such as one with a checkout of each service. */
    private Map<Path, String> checkouts() {
        if (Files.exists(projectPath.resolve(GIT_DIRECTORY))) {
            return Map.of();
        }
        try (Stream<Path> paths = Files.find(projectPath, MAX_CHECKOUT_DEPTH + 1,
                (path, attributes) -> path.endsWith(GIT_DIRECTORY))) {
            return paths.map(Path::getParent).collect(Collectors.toMap(path -> path,
                path -> projectPath.relativize(path).toString().replace('\\', '/'), (first, second) -> first, TreeMap::new));
        } catch (IOException | UncheckedIOException e) {
            log.debug("Could not look for repositories: {}", e.getMessage());
            return Map.of();
        }
    }

    private static boolean hasOwnRepositories(ProjectConfig config) {
        return config.repositories() != null && !config.repositories().equals(ProjectConfig.defaults().repositories());
    }

    private List<String> repositoryNames(ProjectConfig config) {
        if (!hasOwnRepositories(config) && !checkouts().isEmpty()) {
            return List.copyOf(checkouts().values());
        }
        return config.repositories() == null ? List.of() : config.repositories().stream()
            .map(repository -> repository.name() != null ? repository.name() : repository.path())
            .filter(Objects::nonNull)
            .toList();
    }

    private Map<Path, String> repositoryNamesByPath(ProjectConfig config) {
        Map<Path, String> names = new HashMap<>();
        if (!hasOwnRepositories(config)) {
            names.putAll(checkouts());
        }
        if (config.repositories() == null) {
            names.put(projectPath, projectName(config));
            return names;
        }
        config.repositories().forEach(repository -> {
            Path path = projectPath.resolve(repository.path() != null ? repository.path() : ".").normalize();
            names.putIfAbsent(path, repository.name() != null ? repository.name() : String.valueOf(path.getFileName()));
        });
        return names;
    }

    private static String service(MessageFlow.Origin origin) {
        return origin == null ? null : origin.service();
    }

    private Component withRelativePath(Component component) {
        if (component.repository() == null || !Path.of(component.repository()).startsWith(projectPath)) {
            return component;
        }
        String relative = projectPath.relativize(Path.of(component.repository())).toString();
        return new Component(component.id(), component.name(), component.type(), component.description(),
            component.technology(), relative.isEmpty() ? "." : relative, component.metadata());
    }

    /**
     * Aggregates all scan results into a unified ArchitectureModel.
     */
    private ArchitectureModel aggregateResults(Map<String, ScanResult> scanResults, ProjectConfig config, List<Scanner> scanners) {
        log.debug("Aggregating scan results into ArchitectureModel");

        List<Component> allComponents = new ArrayList<>();
        List<Dependency> allDependencies = new ArrayList<>();
        List<ApiEndpoint> allApiEndpoints = new ArrayList<>();
        List<MessageFlow> allMessageFlows = new ArrayList<>();
        List<DataEntity> allDataEntities = new ArrayList<>();
        List<DataEntity> sqlTables = new ArrayList<>();
        List<Relationship> allRelationships = new ArrayList<>();

        for (ScanResult result : scanResults.values()) {
            if (result.success()) {
                allComponents.addAll(result.components());
                allDependencies.addAll(result.dependencies());
                allApiEndpoints.addAll(result.apiEndpoints());
                allMessageFlows.addAll(result.messageFlows());
                (SQL_SCANNERS.contains(result.scannerId()) ? sqlTables : allDataEntities).addAll(result.dataEntities());
                allRelationships.addAll(result.relationships());
            }
        }

        TableMerger tables = TableMerger.merge(allDataEntities, sqlTables, allRelationships);
        allDataEntities = new ArrayList<>(tables.entities());
        TableReferences tableReferences = new TableReferences(allDataEntities);
        allRelationships = new ArrayList<>(tables.relationships().stream().map(tableReferences::resolve).toList());

        // Deduplicate components, dependencies, etc. by unique keys
        allComponents = deduplicateByKey(allComponents, Component::id);

        // Link findings to components, so diagrams connect what different scanners found
        ComponentReferences references = new ComponentReferences(allComponents);
        allDependencies.replaceAll(references::link);
        allApiEndpoints.replaceAll(references::link);
        allMessageFlows.replaceAll(references::link);
        allDataEntities.replaceAll(references::link);
        // A table can have the same name as a service
        Set<String> tableNames = allDataEntities.stream().map(DataEntity::name).collect(java.util.stream.Collectors.toSet());
        allRelationships.replaceAll(link -> ("SQL".equals(link.technology()) || link.description() != null && link.description().startsWith("Foreign key: ")) && tableNames.contains(link.sourceId())
            && tableNames.contains(link.targetId()) ? link : references.link(link));

        ServiceDirectories directories = new ServiceDirectories(projectPath, repositoryNamesByPath(config), allComponents);
        allMessageFlows = directories.addServices(allMessageFlows);

        InternalDependencies internalDependencies = new InternalDependencies(allComponents);
        List<Dependency> externalDependencies = new ArrayList<>();
        for (Dependency dependency : allDependencies) {
            internalDependencies.find(dependency)
                .ifPresentOrElse(allRelationships::add, () -> externalDependencies.add(dependency));
        }
        allDependencies = externalDependencies;

        allDependencies = deduplicateByKey(allDependencies, d -> d.sourceComponentId() + ":" + d.groupId() + ":" + d.artifactId() + ":" + d.version());
        allApiEndpoints = deduplicateByKey(allApiEndpoints, e -> e.componentId() + ":" + e.method() + ":" + e.path());
        allMessageFlows = deduplicateByKey(allMessageFlows, m -> m.topic() + ":" + m.publisherComponentId() + ":" + m.subscriberComponentId()
            + ":" + service(m.publishedIn()) + ":" + service(m.subscribedIn()) + ":" + m.messageType());
        allDataEntities = deduplicateByKey(allDataEntities, e -> e.componentId() + ":" + e.name());
        allRelationships = deduplicateByKey(allRelationships, r -> r.sourceId() + ":" + r.targetId() + ":" + r.type()
            + (r.description() != null && r.description().startsWith("Foreign key: ") ? r.description() : "")); // An order can have two addresses

        // Machine-specific paths would make the saved model differ between checkouts
        allComponents = allComponents.stream().map(this::withRelativePath).toList();

        Deployment deployment = DeploymentBuilder.build(createScanContext(config, null, scanResults), directories,
            projectName(config), scanResults.values().stream().filter(ScanResult::success).map(ScanResult::deployment).toList(),
            allComponents, allRelationships, allDependencies, allMessageFlows, allApiEndpoints, allDataEntities);
        List<LibraryUse> libraryUses = LibraryUses.find(createScanContext(config, null, scanResults), allComponents, allDependencies);

        Set<String> scannedPatterns = scanners.stream()
            .filter(scanner -> scanResults.containsKey(scanner.getId()))
            .flatMap(scanner -> scanner.getSupportedFilePatterns().stream())
            .collect(java.util.stream.Collectors.toSet());

        // Calculate quality metrics
        com.docarchitect.core.model.ScanQualityReport qualityReport =
            com.docarchitect.core.util.QualityMetricsCalculator.calculateQualityReport(
                scanResults, createScanContext(config, null, scanResults), scannedPatterns);

        // Collect per-scanner statistics
        Map<String, com.docarchitect.core.scanner.ScanStatistics> scannerStats = scanResults.entrySet().stream()
            .filter(e -> e.getValue().statistics() != null)
            .collect(java.util.stream.Collectors.toMap(
                Map.Entry::getKey,
                e -> e.getValue().statistics()
            ));

        return new ArchitectureModel(
            projectName(config),
            projectVersion(config),
            repositoryNames(config),
            allComponents,
            allDependencies,
            allRelationships,
            allApiEndpoints,
            allMessageFlows,
            allDataEntities,
            scanResults.values().stream().filter(ScanResult::success)
                .flatMap(result -> result.apiSchemas().stream()).toList(),
            deployment,
            libraryUses,
            qualityReport,
            scannerStats
        );
    }

    /**
     * Reads the classes in the code, after a scan.
     *
     * @param config configuration of the project
     * @param deployment containers of the scan
     * @return types with the container that they belong to
     */
    List<CodeType> code(ProjectConfig config, Deployment deployment) {
        return CodeStructure.read(createScanContext(config, null, Map.of()), deployment.containers());
    }

    /**
     * Deduplicates a list by a key function, keeping the first occurrence.
     */
    private <T> List<T> deduplicateByKey(List<T> items, java.util.function.Function<T, String> keyExtractor) {
        Map<String, T> seen = new LinkedHashMap<>();
        for (T item : items) {
            String key = keyExtractor.apply(item);
            if (key != null) {
                seen.putIfAbsent(key, item);
            }
        }
        return new ArrayList<>(seen.values());
    }
}
