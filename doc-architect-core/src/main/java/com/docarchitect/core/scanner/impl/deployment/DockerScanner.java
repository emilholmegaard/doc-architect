package com.docarchitect.core.scanner.impl.deployment;

import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.Deployment;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;
import com.docarchitect.core.scanner.DeploymentFacts;
import com.docarchitect.core.scanner.DeploymentFacts.Evidence;
import com.docarchitect.core.scanner.DeploymentFacts.Kind;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractJacksonScanner;
import com.docarchitect.core.scanner.base.AbstractPackageDependencyScanner;
import com.docarchitect.core.util.HostReferences;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Finds Dockerfiles, and reads the services in Docker Compose files and how they use each other.
 *
 * <p>A service calls another one if its environment has the name of the other service as a host. {@code depends_on} only
 * says what starts first, which counts for databases and the like.</p>
 */
public class DockerScanner extends AbstractJacksonScanner {

    private static final String DOCKERFILE = "**/Dockerfile";
    private static final Set<String> COMPOSE_FILES =
        Set.of("**/docker-compose*.yml", "**/docker-compose*.yaml", "**/compose*.yml", "**/compose*.yaml",
            "**/docker-compose/**/*.yml", "**/docker-compose/**/*.yaml", "**/compose/**/*.yml", "**/compose/**/*.yaml");
    private static final Pattern PUBLISHED_PORT = Pattern.compile("(?:^|:)(\\d{2,5}):\\d+(?:/\\w+)?$");
    /** Workflows have similar names, and setups for tests have parts that don't run in production. */
    private static final Pattern IGNORED =
        Pattern.compile("(^|.*/)(\\.(github|devcontainer|circleci)|(e2e|tests?|testing|integration-?tests?)([_-][^/]*)?)/.*");
    private static final String TRAEFIK = "traefik";

    @Override
    public String getId() {
        return "docker";
    }

    @Override
    public String getDisplayName() {
        return "Docker Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of();
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Stream.concat(COMPOSE_FILES.stream(), Stream.of(DOCKERFILE)).collect(Collectors.toSet());
    }

    @Override
    public int getPriority() {
        return 90;
    }

    @Override
    public boolean appliesTo(ScanContext context) {
        return hasAnyFiles(context, getSupportedFilePatterns().toArray(String[]::new));
    }

    @Override
    public ScanResult scan(ScanContext context) {
        Map<String, Component> containers = new LinkedHashMap<>();
        Set<Relationship> relationships = new LinkedHashSet<>();
        List<String> warnings = new ArrayList<>();
        Map<Path, Set<String>> names = new HashMap<>();
        Map<Path, JsonNode> files = new LinkedHashMap<>();
        COMPOSE_FILES.stream().flatMap(context::findFiles).distinct().sorted().forEach(file -> {
            String path = AbstractPackageDependencyScanner.relativePath(context, file);
            if (IGNORED.matcher(path).matches()) {
                return;
            }
            try {
                JsonNode services = ComposeFile.services(file);
                files.put(file, services);
                services.fieldNames().forEachRemaining(name ->
                    names.computeIfAbsent(file.getParent(), key -> new LinkedHashSet<>()).add(name));
                services.properties().forEach(service -> containers.merge(service.getKey() + "\n" + path,
                    container(context, file, path, service.getKey(), service.getValue()), (first, second) -> first));
            } catch (IOException e) {
                log.warn("Failed to read {}: {}", path, e.getMessage());
                warnings.add(path + " isn't a valid YAML file");
            }
        });
        // A project can have its services in several files that are used together
        files.forEach((file, services) ->
            relationships.addAll(relationships(services, names.getOrDefault(file.getParent(), Set.of()))));
        List<Evidence> evidence = context.findFiles(DOCKERFILE).sorted().map(file ->
            new Evidence(AbstractPackageDependencyScanner.relativePath(context, file), Kind.DOCKERFILE, null)).toList();
        return ScanResult.of(getId(),
            new DeploymentFacts(List.copyOf(containers.values()), List.copyOf(relationships), evidence), warnings);
    }

    private static Component container(ScanContext context, Path file, String path, String name, JsonNode service) {
        Path directory = directory(file.getParent(), service.path("build"));
        String image = service.path("image").asText(null);
        Map<String, String> metadata = new TreeMap<>(Map.of(Deployment.SOURCE, path));
        String ports = service.path("ports").valueStream()
            .map(port -> port.isObject() ? port.path("published").asText("") : publishedPort(port.asText()))
            .filter(port -> port.matches("\\d+")).collect(Collectors.joining(","));
        if (!ports.isEmpty()) {
            metadata.put(DeploymentFacts.PORTS, ports);
        }
        return new Component(name, name, ComponentType.UNKNOWN, null, image,
            directory == null ? null : context.rootPath().relativize(directory).toString(), metadata);
    }

    /** Returns the first port in a text such as "127.0.0.1:8080:80". */
    private static String publishedPort(String mapping) {
        Matcher matcher = PUBLISHED_PORT.matcher(mapping);
        return matcher.find() ? matcher.group(1) : "";
    }

    /** The Dockerfile says more than the context, because all services can have the whole project as their context. */
    private static Path directory(Path parent, JsonNode build) {
        String context = build.isTextual() ? build.asText() : build.path("context").asText(build.isObject() ? "." : null);
        if (context == null || context.contains("://") || context.contains("$")) {
            return null;
        }
        Path directory = parent.resolve(context).normalize();
        String dockerfile = build.path("dockerfile").asText("Dockerfile");
        Path dockerDirectory = directory.resolve(dockerfile).normalize().getParent();
        return Files.isDirectory(dockerDirectory) ? dockerDirectory : directory;
    }

    private static List<Relationship> relationships(JsonNode services, Set<String> names) {
        List<Relationship> relationships = new ArrayList<>();
        services.properties().forEach(service -> {
            String source = service.getKey();
            String environment = text(service.getValue().path("environment")) + text(service.getValue().path("command"))
                + service.getValue().path(ComposeFile.MOUNTED).asText("");
            names.forEach(target -> {
                if (!target.equals(source) && HostReferences.mentions(environment, target)) {
                    boolean isHttp = Pattern.compile("https?://" + Pattern.quote(target) + "\\b").matcher(environment).find();
                    relationships.add(new Relationship(source, target, RelationshipType.CALLS, null, isHttp ? "HTTP" : null));
                }
            });
            JsonNode dependsOn = service.getValue().path("depends_on");
            Stream<String> targets = dependsOn.isArray() ? dependsOn.valueStream().map(JsonNode::asText)
                : dependsOn.propertyStream().map(Map.Entry::getKey);
            targets.forEach(target ->
                relationships.add(new Relationship(source, target, RelationshipType.DEPENDS_ON, null, null)));
            if (text(service.getValue().path("labels")).contains("traefik.enable=true")) {
                services.properties().stream().filter(other -> other.getValue().path("image").asText("").contains(TRAEFIK))
                    .forEach(proxy -> relationships.add(
                        new Relationship(proxy.getKey(), source, RelationshipType.CALLS, null, "HTTP")));
            }
        });
        return relationships;
    }

    /** Returns lists and maps as lines of the form "name=value". */
    private static String text(JsonNode node) {
        StringBuilder text = new StringBuilder("\n");
        if (node.isObject()) {
            node.properties().forEach(entry ->
                text.append(entry.getKey()).append('=').append(entry.getValue().asText()).append('\n'));
        } else if (node.isArray()) {
            node.forEach(value -> text.append(value.asText()).append('\n'));
        } else {
            text.append(node.asText("")).append('\n');
        }
        return text.toString();
    }
}
