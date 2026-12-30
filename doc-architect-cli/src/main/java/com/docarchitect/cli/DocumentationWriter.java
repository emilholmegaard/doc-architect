package com.docarchitect.cli;

import com.docarchitect.core.config.ProjectConfig;
import com.docarchitect.core.export.AsyncApiExporter;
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
import java.util.Objects;
import java.util.Locale;
import java.util.HashMap;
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
    private final ProjectConfig.GeneratorConfigSettings generatorSettings;

    /**
     * Creates a writer.
     *
     * @param project project configuration; settings that are missing get their default
     */
    DocumentationWriter(ProjectConfig project) {
        this.config = project.output() != null ? project.output() : new ProjectConfig.OutputConfig(null, null);
        this.generatorSettings = project.generators() != null
            ? project.generators() : new ProjectConfig.GeneratorConfigSettings(null, null);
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

        ProjectConfig.OpenApiConfig openApi = config.openapi();
        if (openApi != null && Boolean.TRUE.equals(openApi.enabled())) {
            String path = Objects.requireNonNullElse(openApi.path(), layout == OutputLayout.FLAT ? "openapi.yaml" : "api/openapi.yaml");
            boolean asJson = path.endsWith(".json");
            files.add(new GeneratedFile(path, OpenApiExporter.export(model,
                new OpenApiExporter.Info(openApi.title(), openApi.version(), openApi.description()), asJson),
                asJson ? "application/json" : "application/yaml"));
        }
        ProjectConfig.ExportConfig asyncApi = config.asyncapi();
        if (asyncApi != null && Boolean.TRUE.equals(asyncApi.enabled())) {
            String directory = Objects.requireNonNullElse(asyncApi.path(), "asyncapi").replaceAll("/+$", "");
            AsyncApiExporter.export(model).forEach((service, document) ->
                files.add(new GeneratedFile(directory + "/" + service + ".yaml", document, "application/yaml")));
        }
        ProjectConfig.ExportConfig json = config.json();
        if (json == null || !Boolean.FALSE.equals(json.enabled())) {
            files.add(new GeneratedFile(json == null || json.path() == null ? DEFAULT_MODEL_FILE : json.path(),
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
            GeneratorConfig settings = generatorConfig(generator, types);
            for (DiagramType type : new TreeSet<>(generator.getSupportedDiagramTypes())) {
                if (types.contains(type)) {
                    GeneratedDiagram diagram = generator.generate(model, type, settings);
                    files.add(new GeneratedFile(layout.resolve(generator.getId(), type, diagram), diagram.content(),
                        "json".equals(diagram.fileExtension()) ? "application/json" : "text/markdown"));
                }
            }
        }
        return files;
    }

    /** Returns the settings of a generator. It can link to its API catalog if that is created too. */
    private GeneratorConfig generatorConfig(DiagramGenerator generator, Set<DiagramType> types) {
        GeneratorConfig defaults = GeneratorConfig.defaults();
        Map<String, Object> settings = new HashMap<>(generatorSettings.settingsOf(generator.getId()));
        if (generator.getSupportedDiagramTypes().containsAll(Set.of(DiagramType.API_CATALOG, DiagramType.MESSAGE_FLOW))
            && types.contains(DiagramType.API_CATALOG)) {
            Path catalog = Path.of(path(generator, DiagramType.API_CATALOG));
            Path flows = Path.of(path(generator, DiagramType.MESSAGE_FLOW));
            Path directory = flows.getParent();
            settings.put("apiCatalogPath",
                (directory == null ? catalog : directory.relativize(catalog)).toString().replace('\\', '/'));
        }
        return new GeneratorConfig(defaults.theme(), defaults.includeExternal(), defaults.maxDepth(), settings);
    }

    private String path(DiagramGenerator generator, DiagramType type) {
        String name = type.name().toLowerCase(Locale.ROOT).replace('_', '-');
        return layout.resolve(generator.getId(), type, new GeneratedDiagram(name, "", generator.getFileExtension()));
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
}
