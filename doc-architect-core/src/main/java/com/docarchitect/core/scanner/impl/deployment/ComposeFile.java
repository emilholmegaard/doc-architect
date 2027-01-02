package com.docarchitect.core.scanner.impl.deployment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads the services of a Docker Compose file the way Docker Compose does.
 *
 * <p>Large projects share settings with YAML anchors and keep host names in a {@code .env} file. Without them, a service
 * with {@code environment: [CART_ADDR]} has no connection to the cart.
 */
final class ComposeFile {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern VARIABLE = Pattern.compile("\\$(?:\\{(\\w+)(?::?[-?+]([^{}]*))?}|(\\w+))");
    private static final Pattern SETTING =
        Pattern.compile("^[ \\t]*(?:export[ \\t]+)?(\\w+)[ \\t]*=[ \\t]*(.*?)[ \\t\\r]*$", Pattern.MULTILINE);
    /** Compose has its own tags for overrides, for example {@code ports: !reset []}. */
    private static final Pattern TAG = Pattern.compile("(?<=[:\\-] )!(?:reset|override)\\b");
    /** Name of a field with the text of the configuration files that a service gets. */
    static final String MOUNTED = "x-mounted-files";
    private static final Pattern CONFIGURATION = Pattern.compile(".*\\.(conf|cfg|cnf|ini|toml|ya?ml|json|xml|properties|env|py|lua|template|tmpl|tftpl|cue|river|alloy)|[Cc]addyfile");
    private static final Pattern COMMENT_LINE = Pattern.compile("^\\s*(#|//|;|--).*$", Pattern.MULTILINE);
    private static final long MAX_FILE_SIZE = 200_000;
    private static final int MAX_ALIASES = 5_000;
    private static final int MAX_STEPS = 5;

    private ComposeFile() {
        // Utility class
    }

    /**
     * Reads a file, with anchors, variables and environment files filled in.
     *
     * @param file Docker Compose file
     * @return services by name; empty if the file has none
     * @throws IOException if the file can't be read or isn't valid YAML
     */
    static JsonNode services(Path file) throws IOException {
        LoaderOptions options = new LoaderOptions();
        options.setMaxAliasesForCollections(MAX_ALIASES);
        JsonNode content;
        try {
            content = JSON.valueToTree(
                new Yaml(new SafeConstructor(options)).load(TAG.matcher(Files.readString(file)).replaceAll("")));
        } catch (YAMLException | IllegalArgumentException e) {
            throw new IOException(e.getMessage(), e);
        }
        Map<String, String> variables = settings(file.resolveSibling(".env"));
        JsonNode services = fill(content, variables).path("services");
        services.forEach(service -> {
            if (service instanceof ObjectNode object) {
                object.set("environment", environment(object, file, variables));
                object.put(MOUNTED, mounted(object, file));
            }
        });
        return services;
    }

    /** Returns the environment of a service as an object, with the values of names that are only passed on. */
    private static ObjectNode environment(ObjectNode service, Path file, Map<String, String> variables) {
        ObjectNode result = JSON.createObjectNode();
        JsonNode files = service.path("env_file");
        for (JsonNode entry : files.isArray() ? files : JSON.createArrayNode().add(files)) {
            String path = entry.isObject() ? entry.path("path").asText("") : entry.asText("");
            if (!path.isEmpty() && !path.contains("$")) {
                settings(file.resolveSibling(path)).forEach(result::put);
            }
        }
        JsonNode environment = service.path("environment");
        if (environment.isObject()) {
            environment.properties().forEach(entry -> result.put(entry.getKey(),
                entry.getValue().isNull() ? variables.getOrDefault(entry.getKey(), "") : entry.getValue().asText()));
        } else if (environment.isArray()) {
            environment.forEach(entry -> {
                String[] parts = entry.asText().split("=", 2);
                result.put(parts[0], parts.length == 2 ? parts[1] : variables.getOrDefault(parts[0], ""));
            });
        }
        return result;
    }

    /** Returns the configuration files that are mounted from the project, such as {@code ./nginx.conf:/etc/nginx.conf}. */
    private static String mounted(ObjectNode service, Path file) {
        StringBuilder text = new StringBuilder();
        for (JsonNode volume : service.path("volumes")) {
            String source = volume.isObject() ? volume.path("source").asText("") : volume.asText("").split(":", 2)[0];
            if (!source.startsWith("./") && !source.startsWith("../") || source.contains("$")) {
                continue;
            }
            Path path = file.resolveSibling(source).normalize();
            try (Stream<Path> files = Files.isDirectory(path) ? Files.list(path) : Stream.of(path)) {
                for (Path candidate : files.sorted().toList()) {
                    if (CONFIGURATION.matcher(candidate.getFileName().toString()).matches() && Files.isRegularFile(candidate)
                        && Files.size(candidate) <= MAX_FILE_SIZE) {
                        text.append(COMMENT_LINE.matcher(Files.readString(candidate)).replaceAll("")).append('\n');
                    }
                }
            } catch (IOException | UncheckedIOException e) {
                // A file that isn't text has no host names
                continue;
            }
        }
        return text.toString();
    }

    private static Map<String, String> settings(Path file) {
        Map<String, String> settings = new HashMap<>();
        if (Files.isRegularFile(file)) {
            try {
                SETTING.matcher(Files.readString(file)).results().forEach(setting ->
                    settings.put(setting.group(1), setting.group(2).replaceAll("^([\"'])(.*)\\1$", "$2")));
            } catch (IOException e) {
                return settings;
            }
        }
        Map<String, String> unfilled = Map.copyOf(settings);
        settings.replaceAll((name, value) -> fill(value, unfilled));
        return settings;
    }

    private static JsonNode fill(JsonNode node, Map<String, String> variables) {
        if (node instanceof ObjectNode object) {
            object.properties().forEach(entry -> entry.setValue(fill(entry.getValue(), variables)));
        } else if (node instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) {
                array.set(i, fill(array.get(i), variables));
            }
        } else if (node.isTextual() && node.asText().contains("$")) {
            return JSON.getNodeFactory().textNode(fill(node.asText(), variables));
        }
        return node;
    }

    /** Fills in variables. One without a value and without a default stays as it is. */
    private static String fill(String text, Map<String, String> variables) {
        String result = text;
        for (int i = 0; i < MAX_STEPS && result.contains("$"); i++) {
            String before = result;
            result = VARIABLE.matcher(before).replaceAll(match -> {
                String value = variables.get(match.group(1) != null ? match.group(1) : match.group(3));
                return Matcher.quoteReplacement(value != null && !value.isEmpty() ? value
                    : match.group(2) != null ? match.group(2) : match.group());
            });
            if (result.equals(before)) {
                break;
            }
        }
        return result;
    }
}
