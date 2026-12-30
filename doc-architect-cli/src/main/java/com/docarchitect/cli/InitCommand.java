package com.docarchitect.cli;

import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;

/**
 * Command to initialize DocArchitect configuration.
 *
 * <p>Creates a {@code docarchitect.yaml} configuration file with project-detected defaults.
 * Scanners run in auto mode, where each scanner decides whether it applies to the project.
 *
 * <p><b>Usage:</b>
 * <pre>{@code
 * # Initialize in current directory
 * docarchitect init
 *
 * # Initialize in specific directory
 * docarchitect init /path/to/project
 *
 * # Force overwrite existing configuration
 * docarchitect init --force
 * }</pre>
 */
@Command(
    name = "init",
    description = "Initialize configuration file with project-detected defaults",
    mixinStandardHelpOptions = true
)
public class InitCommand implements Callable<Integer> {

    private static final Logger log = LoggerFactory.getLogger(InitCommand.class);

    @Parameters(
        index = "0",
        description = "Project directory (default: current directory)",
        defaultValue = "."
    )
    private Path projectPath;

    @Option(
        names = {"-f", "--force"},
        description = "Overwrite existing configuration file"
    )
    private boolean force;

    @Option(
        names = {"-o", "--output"},
        description = "Output file name (default: docarchitect.yaml)"
    )
    private String outputFile = "docarchitect.yaml";

    @Override
    public Integer call() {
        try {
            Path configPath = projectPath.resolve(outputFile);

            // Check if config already exists
            if (Files.exists(configPath) && !force) {
                System.err.println("✗ Configuration file already exists: " + configPath + ". Use --force to overwrite.");
                return 1;
            }

            String config = generateConfiguration();

            // Write configuration file
            Files.writeString(configPath, config);

            System.out.println("✓ Created configuration file: " + configPath);
            System.out.println();
            System.out.println("Next steps:");
            System.out.println("  1. Review and customize " + outputFile);
            System.out.println("  2. Run 'docarchitect scan' to generate documentation");

            return 0;

        } catch (IOException e) {
            log.error("Failed to create configuration file", e);
            return 1;
        }
    }

    /**
     * Generates the configuration content.
     *
     * @return YAML configuration
     */
    private String generateConfiguration() {
        Path directory = projectPath.toAbsolutePath().normalize().getFileName();
        String projectName = directory != null ? directory.toString() : "project";

        return """
            # DocArchitect configuration
            # Check it with: docarchitect validate

            project:
              name: "%s"
              version: "1.0.0"

            repositories:
              - name: "main"
                path: "."

            scanners:
              # auto: each scanner decides whether it applies to the project.
              # To limit the scan, use "mode: groups" with "groups", or "mode: explicit" with "enabled".
              # Run "docarchitect list scanners" for all scanner IDs.
              mode: auto
              includeTestCode: false

            generators:
              enabled:
                - mermaid
                - markdown

            output:
              directory: "./docs/architecture"
              generateIndex: true
              layout: hierarchical
              json:
                enabled: true
              openapi:
                enabled: false
              asyncapi:
                enabled: false
            """.formatted(projectName.replace("\\", "\\\\").replace("\"", "\\\""));
    }
}
