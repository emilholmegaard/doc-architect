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
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Checks a {@code docarchitect.yaml} file for mistakes that would otherwise be ignored silently,
 * such as misspelled settings and unknown scanner IDs.
 */
public final class ConfigValidator {

    private static final Map<String, Set<String>> KNOWN_KEYS = Map.of(
        "", Set.of("project", "repositories", "scanners", "generators", "output"),
        "project", Set.of("name", "version", "description"),
        "repositories", Set.of("name", "path"),
        "scanners", Set.of("mode", "enabled", "groups", "config", "includeTestCode", "testCodePatterns"),
        "generators", Set.of("default", "enabled"),
        "output", Set.of("directory", "generateIndex", "layout", "json", "openapi"),
        "output.json", Set.of("enabled", "path"),
        "output.openapi", Set.of("enabled", "path")
    );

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
            } else {
                problems.add("Unknown setting: " + path);
            }
        });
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
