package com.docarchitect.cli;

import com.docarchitect.core.diff.DiffReport;
import com.docarchitect.core.diff.ModelChange;
import com.docarchitect.core.diff.ModelChange.Severity;
import com.docarchitect.core.diff.ModelDiff;
import com.docarchitect.core.export.ModelJson;
import com.docarchitect.core.model.ArchitectureModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import picocli.CommandLine.ArgGroup;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * Command to compare the architecture with a baseline, for example in CI.
 *
 * <p>Exit codes: 0 for success, 1 for changes that {@code --fail-on} doesn't allow, and 2 for errors,
 * so a pipeline can tell the last two apart. A failed scanner is an error, because its findings are
 * missing from the comparison.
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

    @ArgGroup(multiplicity = "1")
    private Baseline baseline;

    @Option(names = {"--cache"}, paramLabel = "<directory>",
        description = "With --base, keep the model of the commit in this directory and use it again")
    private Path cacheDirectory;

    @Option(names = {"--current"}, description = "Model file to compare, instead of scanning the project")
    private Path currentFile;

    @Option(names = {"-c", "--config"},
        description = "Configuration file (default: docarchitect.yaml in the project, if present)")
    private Path configPath;

    @Option(names = {"-o", "--output"}, description = "Write the Markdown report to this file instead of the terminal")
    private Path outputFile;

    @Option(names = {"--fail-on"}, paramLabel = "<severity>",
        description = "Exit with code 1 if there are changes of this severity or higher: minor, significant or breaking")
    private Severity failOn;

    @Option(names = {"--fail-on-breaking-changes", "--fail-on-breaking"},
        description = "Same as --fail-on breaking")
    private boolean failOnBreaking;

    @Override
    public Integer call() {
        try {
            List<ModelChange> changes = ModelDiff.compare(baselineModel(), currentModel());
            String report = DiffReport.toMarkdown(changes);

            if (outputFile != null) {
                Path parent = outputFile.toAbsolutePath().getParent();
                Files.createDirectories(parent);
                Files.writeString(outputFile, report);
                System.out.println("✓ Wrote report to: " + outputFile);
            } else {
                System.out.print(report);
            }

            Severity limit = failOn == null && failOnBreaking ? Severity.BREAKING : failOn;
            long notAllowed = changes.stream()
                .filter(change -> limit != null && change.severity().compareTo(limit) >= 0).count();
            if (notAllowed > 0) {
                System.err.println("✗ Changes that need approval: " + notAllowed);
                return 1;
            }
            return 0;
        } catch (Exception e) {
            log.debug("Diff failed", e);
            System.err.println("✗ Diff failed: " + e.getMessage());
            return 2;
        }
    }

    private ArchitectureModel baselineModel() throws Exception {
        if (baseline.file != null) {
            return read(baseline.file);
        }
        GitBase base = GitBase.find(projectPath, baseline.ref);
        System.err.println("Comparing with " + base.description());
        Path cached = cacheDirectory == null ? null : cacheDirectory.resolve(base.commit() + ".json");
        if (cached != null && Files.isRegularFile(cached)) {
            return read(cached);
        }
        ArchitectureModel model = base.scan(System.err);
        if (cached != null) {
            Files.createDirectories(cacheDirectory);
            // Moved into place, so another process never reads half a file
            Path temporary = Files.createTempFile(cacheDirectory, "model", ".tmp");
            Files.writeString(temporary, ModelJson.write(model));
            Files.move(temporary, cached, StandardCopyOption.REPLACE_EXISTING);
        }
        return model;
    }

    private ArchitectureModel currentModel() throws Exception {
        if (currentFile != null) {
            return read(currentFile);
        }
        // Progress goes to standard error, so standard output only has the report
        ProjectScanner scanner = new ProjectScanner(projectPath, System.err);
        return scanner.scanCompletely(scanner.loadConfig(configPath));
    }

    /** What to compare with. */
    private static final class Baseline {

        @Option(names = {"-b", "--baseline"}, description = "Model file to compare with")
        private Path file;

        @Option(names = {"--base"}, paramLabel = "<ref>",
            description = "Git branch, tag or commit to compare with. The commit where the current branch left it is used. "
                + "\"auto\" means the main branch.")
        private String ref;
    }

    private static ArchitectureModel read(Path file) throws Exception {
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("Model file not found: " + file);
        }
        return ModelJson.read(file);
    }
}
