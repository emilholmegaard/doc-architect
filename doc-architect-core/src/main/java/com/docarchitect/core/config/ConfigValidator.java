package com.docarchitect.core.config;

import com.docarchitect.core.renderer.OutputLayout;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Checks a {@code docarchitect.yaml} file for mistakes that would otherwise be ignored silently,
 * such as misspelled settings and unknown scanner IDs.
 */
public final class ConfigValidator {

    private static final Map<String, Set<String>> KNOWN_KEYS = Map.ofEntries(
        Map.entry("", Set.of("project", "repositories", "scanners", "generators", "output", "findings")),
        Map.entry("findings", Set.of("directory")),
        Map.entry("project", Set.of("name", "version", "description")),
        Map.entry("repositories", Set.of("name", "path")),
        Map.entry("scanners", Set.of("mode", "enabled", "groups", "config", "includeTestCode", "testCodePatterns")),
        Map.entry("generators", Set.of("default", "enabled", "mermaid", "markdown")),
        Map.entry("generators.mermaid", Set.of("externalNodes", "restEventFlows", "crudPatterns")),
        Map.entry("generators.mermaid.externalNodes", Set.of("enabled", "defaultName", "nameFromPath")),
        Map.entry("generators.mermaid.restEventFlows", Set.of("enabled", "style", "includeHttpMethod")),
        Map.entry("generators.mermaid.crudPatterns", Set.of("enabled", "style", "showSelfLoops")),
        Map.entry("generators.markdown", Set.of("externalNodes", "restEventFlows", "crudPatterns")),
        Map.entry("generators.markdown.externalNodes", Set.of("enabled", "defaultName", "nameFromPath")),
        Map.entry("generators.markdown.restEventFlows", Set.of("enabled")),
        Map.entry("generators.markdown.crudPatterns", Set.of("enabled", "showSelfLoops")),
        Map.entry("output", Set.of("directory", "generateIndex", "layout", "json", "openapi", "asyncapi")),
        Map.entry("output.json", Set.of("enabled", "path")),
        Map.entry("output.asyncapi", Set.of("enabled", "path")),
        Map.entry("output.openapi", Set.of("enabled", "path", "title", "version", "description"))
    );
    private static final Set<String> SWITCHES = Set.of("enabled", "nameFromPath", "includeHttpMethod", "showSelfLoops");
    private static final Set<String> LINE_STYLES = Set.of("solid", "dashed", "dotted", "thick");

    private ConfigValidator() {
        // Utility class
    }

    /**
     * Validates a configuration file.
     *
     * @param configFile path to the YAML file
     * @param projectPath directory that repository paths are relative to
     * @param scannerIds IDs of all available scanners
     * @param generatorIds IDs of all available generators
     * @return problems found; empty if the configuration is valid
     */
    public static List<String> validate(
        Path configFile, Path projectPath, Set<String> scannerIds, Set<String> generatorIds
    ) {
        List<String> problems = new ArrayList<>();
        ProjectConfig config;
        try {
            checkKeys(new ObjectMapper(new YAMLFactory()).readTree(configFile.toFile()), "", problems);
            config = ConfigLoader.parse(configFile);
        } catch (IOException e) {
            problems.add("Can't read configuration: " + e.getMessage());
            return problems;
        }
        if (config == null) {
            problems.add("The configuration file is empty");
            return problems;
        }

        if (config.repositories() != null) {
            for (ProjectConfig.RepositoryConfig repository : config.repositories()) {
                if (repository.path() == null) {
                    problems.add("repositories: '" + repository.name() + "' has no path");
                } else if (!Files.isDirectory(projectPath.resolve(repository.path()))) {
                    problems.add("repositories: directory not found: " + repository.path());
                }
            }
        }
        if (config.scanners() != null) {
            checkValues("scanners.enabled", config.scanners().enabled(), scannerIds, problems);
            checkValues("scanners.groups", config.scanners().groups(), ScannerGroups.getAvailableGroups(), problems);
        }
        if (config.generators() != null) {
            checkValues("generators.enabled", config.generators().enabled(), generatorIds, problems);
            if (config.generators().defaultGenerator() != null) {
                checkValues("generators.default", List.of(config.generators().defaultGenerator()), generatorIds, problems);
            }
        }
        if (config.output() != null) {
            try {
                OutputLayout.fromName(config.output().layout());
            } catch (IllegalArgumentException e) {
                problems.add("output.layout: unknown value '" + config.output().layout()
                    + "', use hierarchical or flat");
            }
        }
        return problems;
    }

    private static void checkKeys(JsonNode node, String section, List<String> problems) {
        Set<String> known = KNOWN_KEYS.get(section);
        if (known == null) {
            return;
        }
        if (node.isArray()) {
            node.forEach(item -> checkKeys(item, section, problems));
            return;
        }
        node.properties().forEach(entry -> {
            String path = section.isEmpty() ? entry.getKey() : section + "." + entry.getKey();
            if (known.contains(entry.getKey())) {
                checkKeys(entry.getValue(), path, problems);
                if (section.startsWith("generators.")) {
                    checkGeneratorSetting(entry.getKey(), entry.getValue(), path, problems);
                }
            } else {
                problems.add("Unknown setting: " + path);
            }
        });
    }

    private static void checkGeneratorSetting(String name, JsonNode value, String path, List<String> problems) {
        if (SWITCHES.contains(name) && !value.isBoolean()) {
            problems.add(path + ": use true or false, not '" + value.asText() + "'");
        } else if (name.equals("style") && !LINE_STYLES.contains(value.asText().toLowerCase(Locale.ROOT))) {
            problems.add(path + ": unknown value '" + value.asText() + "', use one of " + new TreeSet<>(LINE_STYLES));
        } else if (KNOWN_KEYS.containsKey(path) && !value.isObject()) {
            problems.add(path + ": expected settings such as 'enabled: true'");
        }
    }

    private static void checkValues(String setting, List<String> values, Set<String> known, List<String> problems) {
        if (values == null) {
            return;
        }
        for (String value : values) {
            if (!known.contains(value)) {
                problems.add(setting + ": unknown value '" + value + "', use one of " + new TreeSet<>(known));
            }
        }
    }
}
