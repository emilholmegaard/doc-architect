package com.docarchitect.core.scanner.base;

import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.ApiType;
import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Base class for scanners that find endpoints or tables by reading one source file at a time.
 *
 * <p>Subclasses only read a file. This class finds the files and connects tables to each other when all
 * files are read, because code usually refers to a table by the name of a class in another file.
 */
public abstract class AbstractSourceScanner extends AbstractScanner {

    private static final int PRIORITY = 55;

    /** What has been found so far. */
    protected static final class Findings {

        private record Reference(String table, String field, String target) {
        }

        private final List<ApiEndpoint> endpoints = new ArrayList<>();
        private final List<DataEntity> entities = new ArrayList<>();
        private final Map<String, String> tablesByName = new HashMap<>();
        private final List<Reference> references = new ArrayList<>();
        private final Map<String, Set<DataEntity.Index>> indexes = new HashMap<>();
        private String file;

        /**
         * Adds a REST endpoint.
         *
         * @param component name of the class or module with the endpoint
         * @param method HTTP method, or {@link RouteGroups#ANY}
         * @param path path
         * @param handler name of the code that handles it
         */
        public void endpoint(String component, String method, String path, String handler) {
            endpoints.add(new ApiEndpoint(component, ApiType.REST, path.startsWith("/") ? path : "/" + path, method, handler,
                null, null, null));
        }

        /**
         * Adds a table.
         *
         * @param table name of the table
         * @param codeName name in code, such as a class; other files refer to the table with it
         * @param type "table" or "collection"
         * @param fields columns
         * @param primaryKey columns of the primary key, or null
         * @param description where the table comes from
         */
        public void table(
            String table, String codeName, String type, List<DataEntity.Field> fields, String primaryKey, String description
        ) {
            entities.add(new DataEntity(table, table, type, fields, primaryKey, description, List.of(), file));
            tablesByName.putIfAbsent(codeName, table);
            tablesByName.putIfAbsent(codeName.substring(codeName.lastIndexOf('.') + 1), table);
        }

        /**
         * Says which file the next tables are in. It is set for each file that is read, and only needed when all files are read.
         *
         * @param path path relative to the project
         */
        public void in(String path) {
            file = path;
        }

        /**
         * Adds an index.
         *
         * @param table name of the table
         * @param fields columns in order
         * @param unique whether two rows can't have the same values
         */
        public void index(String table, List<String> fields, boolean unique) {
            if (!fields.isEmpty()) {
                indexes.computeIfAbsent(table, key -> new LinkedHashSet<>()).add(new DataEntity.Index(fields, unique));
            }
        }

        private List<DataEntity> tables() {
            return entities.stream().map(table -> table.withIndexes(List.copyOf(indexes.getOrDefault(table.name(), Set.of())))).toList();
        }

        /**
         * Adds a foreign key. References to unknown tables are left out.
         *
         * @param table table with the key
         * @param field column
         * @param target name of the other table, or of its class
         */
        public void reference(String table, String field, String target) {
            references.add(new Reference(table, field, target));
        }

        /**
         * Returns the table with a name in code.
         *
         * @param codeName name of a class, with or without its package, or the name of the table itself
         * @return name of the table
         */
        public Optional<String> tableOf(String codeName) {
            String table = tablesByName.get(codeName);
            return Optional.ofNullable(table != null ? table : tablesByName.get(codeName.substring(codeName.lastIndexOf('.') + 1)))
                .or(() -> entities.stream().map(DataEntity::name).filter(codeName::equals).findFirst());
        }

        private List<Relationship> relationships(String technology) {
            return references.stream().flatMap(reference -> tableOf(reference.target()).stream().map(target ->
                new Relationship(reference.table(), target, RelationshipType.DEPENDS_ON,
                    "Foreign key: " + reference.table() + "." + reference.field() + " -> " + target, technology)))
                .distinct().toList();
        }
    }

    /**
     * Checks if a file can have something for this scanner.
     *
     * @param content text of the file
     * @return true to read the file
     */
    protected abstract boolean isRelevant(String content);

    /**
     * Reads a file.
     *
     * @param path path relative to the project, with slashes
     * @param content text of the file
     * @param findings to add to
     */
    protected abstract void read(String path, String content, Findings findings);

    /**
     * Returns the technology of the relationships between tables.
     *
     * @return for example "Prisma"
     */
    protected abstract String technology();

    /**
     * Completes the result when all files are read.
     *
     * @param findings to add to
     */
    protected void finish(Findings findings) {
        // Most scanners need nothing
    }

    @Override
    public int getPriority() {
        return PRIORITY;
    }

    @Override
    public boolean appliesTo(ScanContext context) {
        return hasAnyFiles(context, getSupportedFilePatterns().toArray(String[]::new));
    }

    @Override
    public ScanResult scan(ScanContext context) {
        Findings findings = new Findings();
        for (Path file : getSupportedFilePatterns().stream().flatMap(context::findFiles).distinct().sorted().toList()) {
            String path = AbstractPackageDependencyScanner.relativePath(context, file);
            try {
                String content = readFileContent(file);
                if (isRelevant(content)) {
                    findings.in(path);
                    read(path, content, findings);
                }
            } catch (IOException e) {
                log.debug("Failed to read {}: {}", path, e.getMessage());
            }
        }
        findings.in(null);
        finish(findings);
        log.info("Found {} endpoints and {} tables", findings.endpoints.size(), findings.entities.size());
        return buildSuccessResult(List.of(), List.of(), findings.endpoints.stream().distinct().toList(), List.of(),
            findings.tables(), findings.relationships(technology()), List.of());
    }
}
