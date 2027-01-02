package com.docarchitect.core.scanner.base;

import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.ApiSchema;
import com.docarchitect.core.model.ApiType;
import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.MessageFlow;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScanStatistics;
import com.docarchitect.core.util.ApiSchemaLookup;
import com.docarchitect.core.util.TypeExpression;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Base class for scanners that read the fields of the types that REST endpoints and messages carry.
 *
 * <p>Starts with the type names that the API and messaging scanners found, and follows the types of the fields. Only files that
 * declare one of those types are parsed.</p>
 */
public abstract class AbstractApiSchemaScanner extends AbstractScanner {

    /** Runs after all API and messaging scanners. */
    private static final int PRIORITY = 85;
    /** Type names, but not the names of parameters, which have a colon after them. */
    private static final Pattern TYPE_NAME = Pattern.compile("\\b([A-Za-z_]\\w*)\\b(?!\\s*:)");

    /**
     * A type in a source file.
     *
     * @param name simple name
     * @param superTypes names of the types it inherits from
     * @param fields its own fields
     * @param values values of an enum
     */
    public record DeclaredType(
        String name, List<String> superTypes, List<DataEntity.Field> fields, List<String> values
    ) {}

    /** Files of one scan, and which types they declare. */
    private record Sources(Map<Path, String> paths, Map<String, List<Path>> filesByType) {}

    /**
     * Returns the pattern of a type declaration. Its first group is the name of the type.
     *
     * @return pattern that is searched for in each file
     */
    protected abstract Pattern declarationPattern();

    /**
     * Reads the types in a file.
     *
     * @param content content of the file
     * @return all types in the file, including nested ones
     */
    protected abstract List<DeclaredType> parse(String content);

    @Override
    public int getPriority() {
        return PRIORITY;
    }

    @Override
    public boolean appliesTo(ScanContext context) {
        return (restEndpoints(context).findAny().isPresent() || messageFlows(context).findAny().isPresent())
            && super.appliesTo(context);
    }

    private static Stream<ApiEndpoint> restEndpoints(ScanContext context) {
        return context.previousResults().values().stream()
            .flatMap(result -> result.apiEndpoints().stream())
            .filter(endpoint -> endpoint.type() == ApiType.REST);
    }

    /** Returns the flows that were found in a file and not derived from an endpoint. */
    private static Stream<MessageFlow> messageFlows(ScanContext context) {
        return context.previousResults().values().stream()
            .flatMap(result -> result.messageFlows().stream())
            .filter(flow -> flow.messageType() != null && (flow.publishedIn() != null || flow.subscribedIn() != null));
    }

    @Override
    public ScanResult scan(ScanContext context) {
        ScanStatistics.Builder statistics = new ScanStatistics.Builder();
        Sources sources = readSources(context, statistics);
        Map<String, List<Path>> filesByComponent = filesByComponent(context, sources);

        Map<Path, Map<String, DeclaredType>> parsed = new HashMap<>();
        Map<String, ApiSchema> schemas = new TreeMap<>();
        Deque<Map.Entry<Path, String>> open = new ArrayDeque<>();
        Set<Map.Entry<Path, String>> seen = new HashSet<>();
        restEndpoints(context).forEach(endpoint -> {
            Set<String> names = new LinkedHashSet<>();
            Stream.of(endpoint.requestSchema(), endpoint.responseSchema()).filter(schema -> schema != null)
                .forEach(schema -> TYPE_NAME.matcher(schema).results().map(match -> match.group(1))
                    .flatMap(name -> TypeExpression.parse(name).names()).forEach(names::add));
            // Without the file, the endpoint belongs to another language
            for (Path origin : filesByComponent.getOrDefault(endpoint.componentId(), List.of())) {
                names.forEach(name -> closestFiles(sources, name, origin).forEach(file -> open.add(Map.entry(file, name))));
            }
        });
        Map<String, Path> filesByPath = new HashMap<>();
        sources.paths().forEach((file, path) -> filesByPath.put(path, file));
        messageFlows(context).forEach(flow -> Stream.of(flow.publishedIn(), flow.subscribedIn())
            .filter(origin -> origin != null && filesByPath.containsKey(origin.file()))
            .forEach(origin -> TypeExpression.parse(flow.messageType()).names().forEach(name ->
                closestFiles(sources, name, filesByPath.get(origin.file())).forEach(file -> open.add(Map.entry(file, name))))));
        while (!open.isEmpty()) {
            Map.Entry<Path, String> next = open.remove();
            if (!seen.add(next)) {
                continue;
            }
            DeclaredType type = declaration(parsed, next.getKey(), next.getValue());
            if (type == null) {
                continue;
            }
            List<DataEntity.Field> fields = allFields(sources, parsed, next.getKey(), type, new HashSet<>());
            if (fields.isEmpty() && type.values().isEmpty()) {
                continue;
            }
            String file = sources.paths().get(next.getKey());
            schemas.put(file + "#" + type.name(), new ApiSchema(type.name(), file, fields, type.values()));
            fields.stream().flatMap(field -> TypeExpression.parse(field.dataType()).names())
                .forEach(name -> closestFiles(sources, name, next.getKey()).forEach(path -> open.add(Map.entry(path, name))));
        }
        log.info("Found {} API schemas in {} files", schemas.size(), sources.paths().size());
        return new ScanResult(getId(), true, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
            List.copyOf(schemas.values()), null, List.of(), List.of(), statistics.build());
    }

    private Sources readSources(ScanContext context, ScanStatistics.Builder statistics) {
        Map<Path, String> paths = new LinkedHashMap<>();
        Map<String, List<Path>> filesByType = new HashMap<>();
        List<Path> files = getSupportedFilePatterns().stream().flatMap(context::findFiles).distinct().sorted().toList();
        statistics.filesDiscovered(files.size());
        for (Path file : files) {
            statistics.incrementFilesScanned();
            try {
                Matcher declarations = declarationPattern().matcher(readFileContent(file));
                Set<String> names = new LinkedHashSet<>();
                while (declarations.find()) {
                    names.add(declarations.group(1));
                }
                names.forEach(name -> filesByType.computeIfAbsent(name, key -> new ArrayList<>()).add(file));
                paths.put(file, AbstractPackageDependencyScanner.relativePath(context, file));
                statistics.incrementFilesParsedSuccessfully();
            } catch (IOException e) {
                log.warn("Could not read {}: {}", file, e.toString());
                statistics.incrementFilesFailed();
                statistics.addError("File read error", file.getFileName() + ": " + e.getMessage());
            }
        }
        return new Sources(paths, filesByType);
    }

    /** Finds the files of the endpoints. Scanners name a component by its ID, its class or its Python module. */
    private static Map<String, List<Path>> filesByComponent(ScanContext context, Sources sources) {
        Map<String, List<Path>> files = new HashMap<>();
        sources.paths().keySet().forEach(path -> {
            String fileName = path.getFileName().toString();
            files.computeIfAbsent(fileName.substring(0, fileName.lastIndexOf('.')), key -> new ArrayList<>()).add(path);
        });
        files.putAll(sources.filesByType());
        Map<String, String> classNames = new HashMap<>();
        context.previousResults().values().stream().flatMap(result -> result.components().stream())
            .forEach(component -> classNames.put(component.id(), className(component)));
        restEndpoints(context).map(ApiEndpoint::componentId).distinct().toList().forEach(id -> {
            String name = classNames.getOrDefault(id, id);
            List<Path> candidates = files.getOrDefault(name.substring(name.lastIndexOf('.') + 1), List.of());
            String packagePath = name.replace('.', '/');
            List<Path> exact = candidates.stream()
                .filter(path -> name.contains(".") && sources.paths().get(path).contains(packagePath)).toList();
            files.put(id, exact.isEmpty() ? candidates : exact);
        });
        return files;
    }

    private static String className(Component component) {
        return component.metadata().getOrDefault("fullyQualifiedName", component.name());
    }

    /** Returns the files that declare a type and are closest to the file that uses it. */
    private static List<Path> closestFiles(Sources sources, String typeName, Path from) {
        List<Path> candidates = sources.filesByType().getOrDefault(typeName, List.of());
        if (candidates.size() < 2) {
            return candidates;
        }
        String fromFile = sources.paths().get(from);
        int closest = candidates.stream()
            .mapToInt(path -> ApiSchemaLookup.commonSegments(sources.paths().get(path), fromFile)).max().orElse(0);
        return candidates.stream()
            .filter(path -> ApiSchemaLookup.commonSegments(sources.paths().get(path), fromFile) == closest).toList();
    }

    private DeclaredType declaration(Map<Path, Map<String, DeclaredType>> parsed, Path file, String name) {
        return parsed.computeIfAbsent(file, path -> {
            Map<String, DeclaredType> types = new HashMap<>();
            try {
                parse(readFileContent(path)).forEach(type -> types.putIfAbsent(type.name(), type));
            } catch (IOException e) {
                log.warn("Could not read {}: {}", path, e.toString());
            }
            return types;
        }).get(name);
    }

    private List<DataEntity.Field> allFields(
        Sources sources, Map<Path, Map<String, DeclaredType>> parsed, Path file, DeclaredType type, Set<String> visited
    ) {
        if (!visited.add(file + "#" + type.name())) {
            return List.of();
        }
        Map<String, DataEntity.Field> fields = new LinkedHashMap<>();
        for (String superType : type.superTypes()) {
            for (Path superFile : closestFiles(sources, superType, file)) {
                DeclaredType declaration = declaration(parsed, superFile, superType);
                if (declaration != null) {
                    allFields(sources, parsed, superFile, declaration, visited)
                        .forEach(field -> fields.put(field.name(), field));
                }
            }
        }
        type.fields().forEach(field -> fields.put(field.name(), field));
        return List.copyOf(fields.values());
    }
}
