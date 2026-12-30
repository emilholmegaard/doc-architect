package com.docarchitect.cli;

import com.docarchitect.core.config.ProjectConfig;
import com.docarchitect.core.export.ModelJson;
import com.docarchitect.core.export.OpenApiExporter;
import com.docarchitect.core.generator.DiagramGenerator;
import com.docarchitect.core.generator.DiagramType;
import com.docarchitect.core.generator.GeneratedDiagram;
import com.docarchitect.core.generator.GeneratorConfig;
import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.renderer.GeneratedFile;
import com.docarchitect.core.renderer.GeneratedOutput;
import com.docarchitect.core.renderer.OutputLayout;
import com.docarchitect.core.renderer.OutputRenderer;
import com.docarchitect.core.renderer.RenderContext;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Turns an architecture model into documentation files.
 */
final class DocumentationWriter {

    static final String DEFAULT_DIRECTORY = "docs/architecture";
    static final String DEFAULT_MODEL_FILE = "model.json";

    private static final Set<String> DEFAULT_GENERATORS = Set.of("mermaid", "markdown");

    private final ProjectConfig.OutputConfig config;
    private final OutputLayout layout;

    /**
     * Creates a writer.
     *
     * @param config output configuration; null means defaults
     */
    DocumentationWriter(ProjectConfig.OutputConfig config) {
        this.config = config != null ? config : new ProjectConfig.OutputConfig(null, null);
        this.layout = OutputLayout.fromName(this.config.layout());
    }

    /**
     * Discovers all generators via SPI.
     *
     * @return generators sorted by ID
     */
    static List<DiagramGenerator> discoverGenerators() {
        return ServiceLoader.load(DiagramGenerator.class).stream()
            .map(ServiceLoader.Provider::get)
            .sorted(Comparator.comparing(DiagramGenerator::getId))
            .toList();
    }

    /**
     * Returns the generator IDs selected in the configuration.
     *
     * @param config project configuration
     * @return generator IDs
     */
    static Set<String> enabledGenerators(ProjectConfig config) {
        ProjectConfig.GeneratorConfigSettings settings = config.generators();
        if (settings != null && settings.enabled() != null && !settings.enabled().isEmpty()) {
            return Set.copyOf(settings.enabled());
        }
        return settings != null && settings.defaultGenerator() != null
            ? Set.of(settings.defaultGenerator())
            : DEFAULT_GENERATORS;
    }

    /**
     * Creates the complete documentation: all diagrams, exports and the index page.
     *
     * @param model the architecture model
     * @param generatorIds generators to run
     * @return generated files
     */
    GeneratedOutput createFiles(ArchitectureModel model, Set<String> generatorIds) {
        List<GeneratedFile> files = createDiagrams(model, generatorIds, Set.of(DiagramType.values()));

        if (isEnabled(config.openapi(), false)) {
            String path = pathOrDefault(config.openapi(), layout == OutputLayout.FLAT ? "openapi.yaml" : "api/openapi.yaml");
            boolean asJson = path.endsWith(".json");
            files.add(new GeneratedFile(path, OpenApiExporter.export(model, asJson),
                asJson ? "application/json" : "application/yaml"));
        }
        if (isEnabled(config.json(), true)) {
            files.add(new GeneratedFile(pathOrDefault(config.json(), DEFAULT_MODEL_FILE),
                ModelJson.write(model), "application/json"));
        }
        if (!Boolean.FALSE.equals(config.generateIndex())) {
            files.add(new GeneratedFile("index.md", IndexPage.create(model, files), "text/markdown"));
        }
        return new GeneratedOutput(files);
    }

    /**
     * Creates diagrams of the given types.
     *
     * @param model the architecture model
     * @param generatorIds generators to run
     * @param types diagram types to create, where a generator supports them
     * @return generated files in a mutable list
     */
    List<GeneratedFile> createDiagrams(ArchitectureModel model, Set<String> generatorIds, Set<DiagramType> types) {
        List<DiagramGenerator> available = discoverGenerators();
        Set<String> unknown = new TreeSet<>(generatorIds);
        unknown.removeAll(available.stream().map(DiagramGenerator::getId).collect(Collectors.toSet()));
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException("Unknown generators: " + unknown);
        }

        List<GeneratedFile> files = new ArrayList<>();
        for (DiagramGenerator generator : available) {
            if (!generatorIds.contains(generator.getId())) {
                continue;
            }
            for (DiagramType type : new TreeSet<>(generator.getSupportedDiagramTypes())) {
                if (types.contains(type)) {
                    GeneratedDiagram diagram = generator.generate(model, type, GeneratorConfig.defaults());
                    files.add(new GeneratedFile(layout.resolve(generator.getId(), type, diagram), diagram.content(),
                        "json".equals(diagram.fileExtension()) ? "application/json" : "text/markdown"));
                }
            }
        }
        return files;
    }

    /**
     * Writes files to a directory.
     *
     * @param output files to write
     * @param directory target directory
     */
    static void write(GeneratedOutput output, Path directory) {
        ServiceLoader.load(OutputRenderer.class).stream()
            .map(ServiceLoader.Provider::get)
            .filter(renderer -> "filesystem".equals(renderer.getId()))
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("File system renderer not found"))
            .render(output, new RenderContext(directory.toString(), Map.of()));
    }

    private static boolean isEnabled(ProjectConfig.ExportConfig export, boolean defaultValue) {
        return export == null || export.enabled() == null ? defaultValue : export.enabled();
    }

    private static String pathOrDefault(ProjectConfig.ExportConfig export, String defaultPath) {
        return export == null || export.path() == null ? defaultPath : export.path();
    }
}
