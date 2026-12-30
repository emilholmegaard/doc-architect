package com.docarchitect.cli;

import com.docarchitect.core.config.ConfigValidator;
import com.docarchitect.core.generator.DiagramGenerator;
import com.docarchitect.core.scanner.Scanner;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;

/**
 * Command to check a configuration file.
 */
@Command(
    name = "validate",
    description = "Check a configuration file for unknown settings, scanners, generators and missing directories",
    mixinStandardHelpOptions = true
)
public class ValidateCommand implements Callable<Integer> {

    @Parameters(index = "0", description = "Configuration file (default: ${DEFAULT-VALUE})",
        defaultValue = ProjectScanner.DEFAULT_CONFIG_FILE)
    private Path configFile;

    @Override
    public Integer call() {
        if (!Files.isRegularFile(configFile)) {
            System.err.println("✗ Configuration file not found: " + configFile);
            return 1;
        }
        List<String> problems = ConfigValidator.validate(
            configFile,
            configFile.toAbsolutePath().getParent(),
            ProjectScanner.discoverScanners().stream().map(Scanner::getId).collect(Collectors.toSet()),
            DocumentationWriter.discoverGenerators().stream().map(DiagramGenerator::getId).collect(Collectors.toSet())
        );
        if (problems.isEmpty()) {
            System.out.println("✓ " + configFile + " is valid");
            return 0;
        }
        System.err.println("✗ " + configFile + " has problems:");
        problems.forEach(problem -> System.err.println("  - " + problem));
        return 1;
    }
}
