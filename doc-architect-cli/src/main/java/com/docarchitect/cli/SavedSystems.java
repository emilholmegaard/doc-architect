package com.docarchitect.cli;

import com.docarchitect.core.export.ModelJson;
import com.docarchitect.core.model.ArchitectureModel;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Results of earlier scans of several systems, with one directory for each system.
 *
 * <p>Only the results are read, so the source code isn't needed. They are read for every question if they have changed.</p>
 */
final class SavedSystems {

    private static final int MAX_MODEL_DEPTH = 3;
    private static final int MAX_FINDINGS_DEPTH = 4;
    private static final int MAX_LINES = 12;

    private record Loaded(FileTime time, ArchitectureModel model) {
    }

    private final Path directory;
    private final Map<Path, Loaded> models = new HashMap<>();

    /**
     * Creates the reader.
     *
     * @param directory directory with a directory for each system, which has a {@code model.json} and can have a
     *     directory {@code findings} or {@code ai-insights} with the findings of other tools
     */
    SavedSystems(Path directory) {
        this.directory = directory;
    }

    /** Lists the systems with what they consist of. */
    synchronized String list() throws IOException {
        Map<String, Path> files = modelFiles();
        if (files.isEmpty()) {
            return "No scanned systems were found. Each system needs a directory with a model.json.\n";
        }
        StringBuilder sb = new StringBuilder("# Scanned systems (" + files.size() + ")\n\n");
        for (String name : files.keySet()) {
            ArchitectureModel model = model(name);
            sb.append("- **").append(name).append("**: ").append(model.deployment().containers().size()).append(" containers and external systems, ")
                .append(model.apiEndpoints().size()).append(" endpoints, ").append(model.dataEntities().size()).append(" tables or collections, ")
                .append(model.dependencies().size()).append(" libraries. Technologies: ")
                .append(model.deployment().containers().stream().map(container -> container.technology()).filter(text -> text != null).distinct().sorted()
                    .limit(MAX_LINES).collect(Collectors.joining(", "))).append('\n');
        }
        return sb.toString();
    }

    /**
     * Finds a library, product, external system, table or endpoint in all systems.
     *
     * @param text part of the name
     * @return Markdown with a section for each system that has it
     */
    synchronized String search(String text) throws IOException {
        StringBuilder sb = new StringBuilder();
        StringBuilder without = new StringBuilder();
        for (String name : modelFiles().keySet()) {
            String lines = new ArchitectureAnswers(model(name)).mentions(text, MAX_LINES);
            if (lines.isEmpty()) {
                without.append(without.isEmpty() ? "" : ", ").append(name);
            } else {
                sb.append("\n## ").append(name).append("\n\n").append(lines);
            }
        }
        return "# \"" + text + "\" in all systems\n" + sb
            + (without.isEmpty() ? "" : "\nNot found in: " + without + ".\n");
    }

    /**
     * Returns the model of a system.
     *
     * @param name name from {@link #list()}; can be null if there is only one system
     */
    synchronized ArchitectureModel model(String name) throws IOException {
        Path file = modelFiles().get(resolve(name));
        FileTime time = Files.getLastModifiedTime(file);
        Loaded loaded = models.get(file);
        if (loaded == null || !loaded.time().equals(time)) {
            loaded = new Loaded(time, ModelJson.read(file));
            models.put(file, loaded);
        }
        return loaded.model();
    }

    /**
     * Returns the findings of other tools about a system.
     *
     * @param name name from {@link #list()}; can be null if there is only one system
     */
    FindingAnswers findings(String name) throws IOException {
        String known = resolve(name);
        Path system = directory.resolve(known);
        try (Stream<Path> paths = Files.walk(system, MAX_FINDINGS_DEPTH)) {
            return new FindingAnswers(paths.filter(Files::isDirectory)
                .filter(path -> path.endsWith("findings") || path.endsWith("ai-insights"))
                .filter(SavedSystems::hasJson).sorted().findFirst()
                .orElseThrow(() -> new IOException("There are no findings of other tools for " + known + ".")));
        }
    }

    /** Other tools also have directories with these names, for example an empty one for notes. */
    private static boolean hasJson(Path directory) {
        try (Stream<Path> files = Files.list(directory)) {
            return files.anyMatch(file -> file.toString().endsWith(".json"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Only names in the list are valid, so a name can't lead to another directory. */
    private String resolve(String name) throws IOException {
        Map<String, Path> files = modelFiles();
        if (name == null && files.size() == 1) {
            return files.keySet().iterator().next();
        }
        return files.keySet().stream().filter(known -> known.equalsIgnoreCase(name)).findFirst().orElseThrow(() ->
            new IOException((name == null ? "Give the name of a system. " : "There is no system \"" + name + "\". ")
                + "The systems are: " + String.join(", ", files.keySet()) + "."));
    }

    private Map<String, Path> modelFiles() throws IOException {
        Map<String, Path> files = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        try (Stream<Path> systems = Files.list(directory)) {
            for (Path system : systems.filter(Files::isDirectory).toList()) {
                try (Stream<Path> paths = Files.walk(system, MAX_MODEL_DEPTH)) {
                    Optional<Path> model = paths.filter(path -> path.endsWith(DocumentationWriter.DEFAULT_MODEL_FILE)).sorted().findFirst();
                    model.ifPresent(path -> files.put(system.getFileName().toString(), path));
                }
            }
        }
        return new LinkedHashMap<>(files);
    }
}
