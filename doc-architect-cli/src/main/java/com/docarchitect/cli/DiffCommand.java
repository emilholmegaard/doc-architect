package com.docarchitect.cli;

import com.docarchitect.core.diff.DiffReport;
import com.docarchitect.core.diff.ModelChange;
import com.docarchitect.core.diff.ModelDiff;
import com.docarchitect.core.export.ModelJson;
import com.docarchitect.core.model.ArchitectureModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * Command to compare the architecture with a baseline, for example in CI.
 *
 * <p>Exit codes: 0 for success, 1 for breaking changes with {@code --fail-on-breaking-changes},
 * and 2 for errors, so a pipeline can tell the last two apart.
 */
@Command(
    name = "diff",
    description = "Compare the architecture with a baseline model saved by 'scan'",
    mixinStandardHelpOptions = true
)
public class DiffCommand implements Callable<Integer> {

    private static final Logger log = LoggerFactory.getLogger(DiffCommand.class);

    @Parameters(index = "0", description = "Project directory to scan (default: current directory)", defaultValue = ".")
    private Path projectPath;

    @Option(names = {"-b", "--baseline"}, description = "Baseline model file", required = true)
    private Path baselineFile;

    @Option(names = {"--current"}, description = "Model file to compare, instead of scanning the project")
    private Path currentFile;

    @Option(names = {"-c", "--config"},
        description = "Configuration file (default: docarchitect.yaml in the project, if present)")
    private Path configPath;

    @Option(names = {"-o", "--output"}, description = "Write the Markdown report to this file instead of the terminal")
    private Path outputFile;

    @Option(names = {"--fail-on-breaking-changes", "--fail-on-breaking"},
        description = "Exit with code 1 if there are breaking changes")
    private boolean failOnBreaking;

    @Override
    public Integer call() {
        try {
            ArchitectureModel baseline = read(baselineFile);
            List<ModelChange> changes = ModelDiff.compare(baseline, currentModel());
            String report = DiffReport.toMarkdown(changes);

            if (outputFile != null) {
                Path parent = outputFile.toAbsolutePath().getParent();
                Files.createDirectories(parent);
                Files.writeString(outputFile, report);
                System.out.println("✓ Wrote report to: " + outputFile);
            } else {
                System.out.print(report);
            }

            long breaking = changes.stream().filter(ModelChange::breaking).count();
            if (failOnBreaking && breaking > 0) {
                System.err.println("✗ Breaking changes: " + breaking);
                return 1;
            }
            return 0;
        } catch (Exception e) {
            log.debug("Diff failed", e);
            System.err.println("✗ Diff failed: " + e.getMessage());
            return 2;
        }
    }

    private ArchitectureModel currentModel() throws Exception {
        if (currentFile != null) {
            return read(currentFile);
        }
        // Progress goes to standard error, so standard output only has the report
        ProjectScanner scanner = new ProjectScanner(projectPath, System.err);
        return scanner.scan(scanner.loadConfig(configPath));
    }

    private static ArchitectureModel read(Path file) throws Exception {
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("Model file not found: " + file);
        }
        return ModelJson.read(file);
    }
}
