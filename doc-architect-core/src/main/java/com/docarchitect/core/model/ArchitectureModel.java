package com.docarchitect.core.model;

import com.docarchitect.core.scanner.ScanStatistics;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Central aggregation of all scan results into a unified architecture model.
 *
 * <p>This is the intermediate representation that bridges scanners and generators.
 * Scanners populate this model via {@link com.docarchitect.core.scanner.ScanResult}s,
 * and generators consume it to produce diagrams.
 *
 * @param projectName project or system name
 * @param projectVersion project version
 * @param repositories list of scanned repositories
 * @param components discovered components
 * @param dependencies library/framework dependencies
 * @param relationships relationships between components
 * @param apiEndpoints API endpoints exposed by components
 * @param messageFlows message flows between components
 * @param dataEntities data entities (tables, collections, etc.)
 * @param apiSchemas types that API endpoints receive and return
 * @param deployment what runs when the system is deployed
 * @param libraryUses where libraries are declared and imported
 * @param qualityReport overall scan quality metrics
 * @param scannerStatistics per-scanner execution statistics
 */
public record ArchitectureModel(
    String projectName,
    String projectVersion,
    List<String> repositories,
    List<Component> components,
    List<Dependency> dependencies,
    List<Relationship> relationships,
    List<ApiEndpoint> apiEndpoints,
    List<MessageFlow> messageFlows,
    List<DataEntity> dataEntities,
    List<ApiSchema> apiSchemas,
    Deployment deployment,
    List<LibraryUse> libraryUses,
    ScanQualityReport qualityReport,
    Map<String, ScanStatistics> scannerStatistics
) {
    /**
     * Compact constructor with validation.
     */
    public ArchitectureModel {
        Objects.requireNonNull(projectName, "projectName must not be null");
        if (projectVersion == null) {
            projectVersion = "unknown";
        }
        if (repositories == null) {
            repositories = List.of();
        }
        if (components == null) {
            components = List.of();
        }
        if (dependencies == null) {
            dependencies = List.of();
        }
        if (relationships == null) {
            relationships = List.of();
        }
        if (apiEndpoints == null) {
            apiEndpoints = List.of();
        }
        if (messageFlows == null) {
            messageFlows = List.of();
        }
        if (apiSchemas == null) {
            apiSchemas = List.of();
        }
        if (deployment == null) {
            deployment = Deployment.empty();
        }
        libraryUses = libraryUses == null ? List.of() : libraryUses;
        if (dataEntities == null) {
            dataEntities = List.of();
        }
        // qualityReport and scannerStatistics can be null for backward compatibility
    }

    /**
     * Creates a model without the uses of libraries.
     *
     * @param projectName name of the project
     * @param projectVersion version of the project
     * @param repositories names of the repositories
     * @param components all components
     * @param dependencies external dependencies
     * @param relationships relationships between components
     * @param apiEndpoints API endpoints
     * @param messageFlows message flows
     * @param dataEntities tables and collections
     * @param apiSchemas schemas of APIs
     * @param deployment what runs
     * @param qualityReport quality of the scan, or null
     * @param scannerStatistics statistics of each scanner, or null
     */
    public ArchitectureModel(
        String projectName, String projectVersion, List<String> repositories, List<Component> components,
        List<Dependency> dependencies, List<Relationship> relationships, List<ApiEndpoint> apiEndpoints,
        List<MessageFlow> messageFlows, List<DataEntity> dataEntities, List<ApiSchema> apiSchemas, Deployment deployment,
        ScanQualityReport qualityReport, Map<String, ScanStatistics> scannerStatistics
    ) {
        this(projectName, projectVersion, repositories, components, dependencies, relationships, apiEndpoints,
            messageFlows, dataEntities, apiSchemas, deployment, List.of(), qualityReport, scannerStatistics);
    }

    /**
     * Creates a model without API schemas and deployment.
     *
     * @param projectName name of the project
     * @param projectVersion version of the project
     * @param repositories scanned repositories
     * @param components discovered components
     * @param dependencies external dependencies
     * @param relationships relationships between components
     * @param apiEndpoints API endpoints
     * @param messageFlows message flows
     * @param dataEntities data entities
     * @param qualityReport scan quality, can be null
     * @param scannerStatistics statistics for each scanner, can be null
     */
    public ArchitectureModel(
        String projectName, String projectVersion, List<String> repositories, List<Component> components,
        List<Dependency> dependencies, List<Relationship> relationships, List<ApiEndpoint> apiEndpoints,
        List<MessageFlow> messageFlows, List<DataEntity> dataEntities, ScanQualityReport qualityReport,
        Map<String, ScanStatistics> scannerStatistics
    ) {
        this(projectName, projectVersion, repositories, components, dependencies, relationships, apiEndpoints,
            messageFlows, dataEntities, List.of(), null, List.of(), qualityReport, scannerStatistics);
    }
}
