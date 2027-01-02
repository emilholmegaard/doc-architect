package com.docarchitect.core.scanner;

import com.docarchitect.core.model.*;
import java.util.List;
import java.util.Objects;

/**
 * Result returned by a scanner after execution.
 *
 * @param scannerId ID of the scanner that produced this result
 * @param success whether the scan completed successfully
 * @param components discovered components
 * @param dependencies discovered dependencies
 * @param apiEndpoints discovered API endpoints
 * @param messageFlows discovered message flows
 * @param dataEntities discovered data entities
 * @param relationships discovered relationships
 * @param apiSchemas types that API endpoints receive and return
 * @param deployment what runs on its own, and how deployment files connect it
 * @param warnings non-fatal issues encountered during scanning
 * @param errors fatal errors that prevented complete scanning
 * @param statistics parsing statistics (files scanned, success rates, errors)
 */
public record ScanResult(
    String scannerId,
    boolean success,
    List<Component> components,
    List<Dependency> dependencies,
    List<ApiEndpoint> apiEndpoints,
    List<MessageFlow> messageFlows,
    List<DataEntity> dataEntities,
    List<Relationship> relationships,
    List<ApiSchema> apiSchemas,
    DeploymentFacts deployment,
    List<String> warnings,
    List<String> errors,
    ScanStatistics statistics
) {
    /**
     * Compact constructor with validation.
     */
    public ScanResult {
        Objects.requireNonNull(scannerId, "scannerId must not be null");
        if (components == null) {
            components = List.of();
        }
        if (dependencies == null) {
            dependencies = List.of();
        }
        if (apiEndpoints == null) {
            apiEndpoints = List.of();
        }
        if (messageFlows == null) {
            messageFlows = List.of();
        }
        if (dataEntities == null) {
            dataEntities = List.of();
        }
        if (apiSchemas == null) {
            apiSchemas = List.of();
        }
        if (deployment == null) {
            deployment = DeploymentFacts.empty();
        }
        if (relationships == null) {
            relationships = List.of();
        }
        if (warnings == null) {
            warnings = List.of();
        }
        if (errors == null) {
            errors = List.of();
        }
        if (statistics == null) {
            statistics = ScanStatistics.empty();
        }
    }

    /**
     * Creates a result without API schemas.
     *
     * @param scannerId ID of the scanner
     * @param success true if the scan succeeded
     * @param components discovered components
     * @param dependencies discovered dependencies
     * @param apiEndpoints discovered API endpoints
     * @param messageFlows discovered message flows
     * @param dataEntities discovered data entities
     * @param relationships discovered relationships
     * @param warnings warnings during the scan
     * @param errors errors during the scan
     * @param statistics scan statistics
     */
    public ScanResult(
        String scannerId, boolean success, List<Component> components, List<Dependency> dependencies,
        List<ApiEndpoint> apiEndpoints, List<MessageFlow> messageFlows, List<DataEntity> dataEntities,
        List<Relationship> relationships, List<String> warnings, List<String> errors, ScanStatistics statistics
    ) {
        this(scannerId, success, components, dependencies, apiEndpoints, messageFlows, dataEntities, relationships,
            List.of(), null, warnings, errors, statistics);
    }

    /**
     * Creates a result that only says what runs.
     *
     * @param scannerId scanner ID
     * @param deployment what the scanner found
     * @param warnings non-fatal issues
     * @return successful result
     */
    public static ScanResult of(String scannerId, DeploymentFacts deployment, List<String> warnings) {
        return new ScanResult(scannerId, true, null, null, null, null, null, null, null, deployment, warnings, null, null);
    }

    /**
     * Creates a successful scan result with no findings.
     *
     * @param scannerId scanner ID
     * @return empty successful result
     */
    public static ScanResult empty(String scannerId) {
        return new ScanResult(
            scannerId,
            true,
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            ScanStatistics.empty()
        );
    }

    /**
     * Creates a failed scan result with errors.
     *
     * @param scannerId scanner ID
     * @param errors error messages
     * @return failed result
     */
    public static ScanResult failed(String scannerId, List<String> errors) {
        return new ScanResult(
            scannerId,
            false,
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            errors,
            ScanStatistics.empty()
        );
    }

    /**
     * Returns true if this result has any findings.
     *
     * @return true if components, dependencies, APIs, etc. were found
     */
    public boolean hasFindings() {
        return !components.isEmpty()
            || !dependencies.isEmpty()
            || !apiEndpoints.isEmpty()
            || !messageFlows.isEmpty()
            || !dataEntities.isEmpty()
            || !relationships.isEmpty()
            || !apiSchemas.isEmpty()
            || !deployment.isEmpty();
    }
}
