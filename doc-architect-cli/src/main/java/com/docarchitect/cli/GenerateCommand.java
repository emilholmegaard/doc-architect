package com.docarchitect.cli;

import com.docarchitect.core.config.ProjectConfig;
import com.docarchitect.core.export.ModelJson;
import com.docarchitect.core.generator.DiagramType;
import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.renderer.GeneratedFile;
import com.docarchitect.core.renderer.GeneratedOutput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;

/**
 * Command to generate specific diagram types from a saved model, without scanning again.
 */
@Command(
    name = "generate",
    description = "Generate diagrams from the architecture model saved by 'scan'",
    mixinStandardHelpOptions = true
)
public class GenerateCommand implements Callable<Integer> {

    private static final Logger log = LoggerFactory.getLogger(GenerateCommand.class);

    @Option(names = {"-t", "--type"}, required = true,
        description = "Diagram type: all, c4-context, c4-container, c4-component, dependency-graph, "
            + "package-dependencies, er-diagram, message-flow, sequence or api-catalog")
    private String diagramType;

    @Option(names = {"-g", "--generator"}, split = ",",
        description = "Generators to use (default: ${DEFAULT-VALUE})", defaultValue = "mermaid,markdown")
    private Set<String> generators;

    @Option(names = {"-i", "--input"}, description = "Model file (default: ${DEFAULT-VALUE})",
        defaultValue = "docs/architecture/model.json")
    private Path inputModel;

    @Option(names = {"-o", "--output"}, description = "Output directory (default: ${DEFAULT-VALUE})",
        defaultValue = "docs/architecture")
    private Path outputDir;

    @Option(names = {"-c", "--config"},
        description = "Configuration file (default: docarchitect.yaml in the current directory, if it exists)")
    private Path configPath;

    @Override
    public Integer call() {
        try {
            if (!Files.isRegularFile(inputModel)) {
                throw new IllegalArgumentException(
                    "Model file not found: " + inputModel + ". Run 'docarchitect scan' first.");
            }
            ProjectConfig config = new ProjectScanner(Path.of(""), System.out).loadConfig(configPath);
            ArchitectureModel model = ModelJson.read(inputModel);
            List<GeneratedFile> files =
                new DocumentationWriter(config).createDiagrams(model, generators, parseTypes(diagramType));
            if (files.isEmpty()) {
                throw new IllegalArgumentException("None of the generators " + generators + " support " + diagramType);
            }
            DocumentationWriter.write(new GeneratedOutput(files), outputDir);
            files.forEach(file -> System.out.println("✓ " + outputDir.resolve(file.relativePath())));
            return 0;
        } catch (Exception e) {
            log.debug("Generate failed", e);
            System.err.println("✗ Generate failed: " + e.getMessage());
            return 1;
        }
    }

    private static Set<DiagramType> parseTypes(String name) {
        if ("all".equalsIgnoreCase(name)) {
            return Set.of(DiagramType.values());
        }
        try {
            return Set.of(DiagramType.valueOf(name.toUpperCase(Locale.ROOT).replace('-', '_')));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown diagram type: " + name + ". Use all or one of "
                + Arrays.stream(DiagramType.values())
                    .map(type -> type.name().toLowerCase(Locale.ROOT).replace('_', '-'))
                    .collect(Collectors.joining(", ")), e);
        }
    }
}
