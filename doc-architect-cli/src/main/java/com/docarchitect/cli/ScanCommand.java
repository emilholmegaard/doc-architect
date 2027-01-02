package com.docarchitect.cli;

import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.docarchitect.core.config.ProjectConfig;
import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.export.ModelJson;
import com.docarchitect.core.renderer.GeneratedFile;
import com.docarchitect.core.renderer.GeneratedOutput;
import com.docarchitect.core.util.BlindSpots;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * Command to scan codebase and generate documentation.
 *
 * <p>Orchestrates the full documentation pipeline:
 * <ol>
 *   <li>Discover and load scanners via SPI</li>
 *   <li>Execute scanners in priority order</li>
 *   <li>Aggregate results into ArchitectureModel</li>
 *   <li>Generate diagrams using configured generators</li>
 *   <li>Render output to configured destinations</li>
 * </ol>
 *
 * <p><b>Usage:</b>
 * <pre>{@code
 * # Scan current directory
 * docarchitect scan
 *
 * # Scan specific directory
 * docarchitect scan /path/to/project
 *
 * # Dry run (no output generated)
 * docarchitect scan --dry-run
 * }</pre>
 */
@Command(
    name = "scan",
    description = "Scan codebase and generate architecture documentation",
    mixinStandardHelpOptions = true
)
public class ScanCommand implements Callable<Integer> {

    private static final Logger log = LoggerFactory.getLogger(ScanCommand.class);

    @Parameters(
        index = "0",
        description = "Project directory (default: current directory)",
        defaultValue = "."
    )
    private Path projectPath;

    @Option(
        names = {"-c", "--config"},
        description = "Configuration file (default: docarchitect.yaml in the project, if present)"
    )
    private Path configPath;

    @Option(
        names = {"--dry-run"},
        description = "Run scanners but don't generate output"
    )
    private boolean dryRun;

    @Option(
        names = {"-o", "--output"},
        description = "Output directory (overrides config)"
    )
    private Path outputDir;

    @Option(
        names = {"--code"},
        description = "Also write code.json with the classes, their members and how they use each other (C4 level 4)"
    )
    private boolean code;

    @Override
    public Integer call() {
        try {
            System.out.println("Scanning project: " + projectPath.toAbsolutePath().normalize());
            System.out.println();

            ProjectScanner scanner = new ProjectScanner(projectPath, System.out);
            ProjectConfig config = scanner.loadConfig(configPath);
            ArchitectureModel model = scanner.scan(config);
            printModelSummary(model);
            scanner.failures().forEach(failure -> System.err.println("⚠ Scanner failed, its findings are missing: " + failure));
            if (model.qualityReport() != null) {
                BlindSpots.messages(model.qualityReport().gaps()).forEach(message -> System.err.println("⚠ " + message));
            }

            if (dryRun) {
                System.out.println("Dry run: no files written");
                return 0;
            }

            DocumentationWriter writer = new DocumentationWriter(config);
            GeneratedOutput output = writer.createFiles(model, DocumentationWriter.enabledGenerators(config));
            Path directory = outputDirectory(config);
            DocumentationWriter.write(output, directory);
            if (code) {
                DocumentationWriter.write(new GeneratedOutput(List.of(new GeneratedFile("code.json",
                    ModelJson.writeCode(scanner.code(config, model.deployment())), "application/json"))), directory);
            }
            System.out.println("✓ Wrote " + output.files().size() + " files to: " + directory);
            System.out.println();
            System.out.println("✓ Scan complete");
            return 0;
        } catch (Exception e) {
            log.debug("Scan failed", e);
            System.err.println("✗ Scan failed: " + e.getMessage());
            return 1;
        }
    }

    private Path outputDirectory(ProjectConfig config) {
        if (outputDir != null) {
            return outputDir.toAbsolutePath().normalize();
        }
        String configured = config.output() != null ? config.output().directory() : null;
        return projectPath.toAbsolutePath()
            .resolve(configured != null ? configured : DocumentationWriter.DEFAULT_DIRECTORY).normalize();
    }

    /**
     * Prints a summary of the architecture model.
     */
    private void printModelSummary(ArchitectureModel model) {
        System.out.println();
        System.out.println("Architecture Model Summary:");
        System.out.println("  Components:     " + model.components().size());
        System.out.println("  Dependencies:   " + model.dependencies().size());
        System.out.println("  API Endpoints:  " + model.apiEndpoints().size());
        System.out.println("  Data Entities:  " + model.dataEntities().size());
        System.out.println("  Message Flows:  " + model.messageFlows().size());
        System.out.println("  Relationships:  " + model.relationships().size());
        System.out.println();
    }
}
