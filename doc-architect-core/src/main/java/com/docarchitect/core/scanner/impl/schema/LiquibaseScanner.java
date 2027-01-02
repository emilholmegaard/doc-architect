package com.docarchitect.core.scanner.impl.schema;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractScanner;
import com.docarchitect.core.scanner.base.XmlElement;
import com.docarchitect.core.util.Technologies;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Finds tables, columns and foreign keys in Liquibase changelogs in XML, YAML and JSON.
 *
 * <p>It translates each change to SQL and runs the result like a SQL migration, so a later change set can change what an earlier
 * one created. Changelogs that another one includes run at that place:</p>
 * <pre>{@code
 * <changeSet id="1" author="sam">
 *     <createTable tableName="orders">
 *         <column name="id" type="BIGINT"><constraints primaryKey="true"/></column>
 *         <column name="user_id" type="BIGINT"/>
 *     </createTable>
 *     <addForeignKeyConstraint constraintName="fk_user" baseTableName="orders" baseColumnNames="user_id"
 *                              referencedTableName="users" referencedColumnNames="id"/>
 * </changeSet>
 * }</pre>
 *
 * <p>{@link SqlMigrationScanner} reads changelogs in SQL.</p>
 *
 * @see SqlTables
 */
public class LiquibaseScanner extends AbstractScanner {

    private static final List<String> FILES = List.of("**/*.xml", "**/*.yaml", "**/*.yml", "**/*.json");
    private static final String ROOT = "databaseChangeLog";
    private static final String TABLE_NAME = "tableName";
    private static final Set<String> NOT_RUN = Set.of("rollback", "preConditions");

    /** An element of a changelog, in the same form for each format. */
    private record Node(String name, Map<String, String> attributes, List<Node> children) {

        private String get(String attribute) {
            return attributes.getOrDefault(attribute, "");
        }

        private Stream<Node> children(String childName) {
            return children.stream().filter(child -> child.name().equals(childName));
        }
    }

    @Override
    public String getId() {
        return "liquibase";
    }

    @Override
    public String getDisplayName() {
        return "Liquibase Changelog Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.SQL, Technologies.JAVA, Technologies.KOTLIN);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.copyOf(FILES);
    }

    @Override
    public int getPriority() {
        return 60;
    }

    @Override
    public boolean appliesTo(ScanContext context) {
        return hasAnyFiles(context, FILES.toArray(String[]::new));
    }

    @Override
    public ScanResult scan(ScanContext context) {
        Map<Path, Node> changelogs = new LinkedHashMap<>();
        for (Path file : FILES.stream().flatMap(context::findFiles).distinct().sorted().toList()) {
            try {
                String content = readFileContent(file);
                if (content.contains(ROOT)) {
                    Node root = file.toString().endsWith(".xml") ? node(XmlElement.read(content)) : yaml(content);
                    if (root.name().equals(ROOT)) {
                        changelogs.put(file, root);
                    }
                }
            } catch (IOException e) {
                log.warn("Failed to read changelog {}: {}", file, e.getMessage());
            }
        }

        Set<Path> included = new HashSet<>();
        changelogs.forEach((file, root) -> root.children().forEach(child -> included.addAll(included(file, child, changelogs.keySet()))));
        List<DataEntity> entities = new ArrayList<>();
        List<Relationship> relationships = new ArrayList<>();
        changelogs.keySet().stream().filter(file -> !included.contains(file)).forEach(file -> {
            SqlTables tables = new SqlTables();
            run(file, changelogs, tables, new HashMap<>(), new HashSet<>());
            entities.addAll(tables.entities());
            relationships.addAll(tables.relationships("SQL"));
        });
        log.info("Found {} tables in {} changelogs", entities.size(), changelogs.size());
        return buildSuccessResult(List.of(), List.of(), List.of(), List.of(), entities, relationships, List.of());
    }

    private static void run(Path file, Map<Path, Node> changelogs, SqlTables tables, Map<String, String> properties, Set<Path> seen) {
        if (!seen.add(file)) {
            return;
        }
        String source = file.getFileName().toString().replaceFirst("\\.\\w+$", "");
        for (Node child : changelogs.get(file).children()) {
            included(file, child, changelogs.keySet()).forEach(other -> run(other, changelogs, tables, properties, seen));
            if (child.name().equals("property")) {
                // The first value counts, because a changelog has one for each database
                properties.putIfAbsent("${" + child.get("name") + "}", child.get("value"));
            } else if (child.name().equals("changeSet")) {
                child.children().stream().filter(change -> !NOT_RUN.contains(change.name())).forEach(change -> {
                    String sql = sql(change);
                    for (Map.Entry<String, String> property : properties.entrySet()) {
                        sql = sql.replace(property.getKey(), property.getValue());
                    }
                    if (!sql.isEmpty()) {
                        tables.run(source, sql, true);
                    }
                });
            }
        }
    }

    /** Returns the changelogs that an element includes. Their paths start at the file, or at a directory of the classpath. */
    private static List<Path> included(Path file, Node node, Set<Path> files) {
        boolean isDirectory = node.name().equals("includeAll");
        String path = node.get(isDirectory ? "path" : "file").replaceFirst("^(?:classpath:)?/*", "");
        if (path.isEmpty() || !isDirectory && !node.name().equals("include")) {
            return List.of();
        }
        Path relative = file.resolveSibling(path).normalize();
        List<Path> nearby = files.stream().filter(other -> isDirectory ? other.startsWith(relative) : other.equals(relative)).toList();
        Path end = Path.of(path).normalize();
        return !nearby.isEmpty() ? nearby : files.stream()
            .filter(other -> !other.equals(file) && (isDirectory ? other.getParent().endsWith(end) : other.endsWith(end))).toList();
    }

    private static String sql(Node change) {
        String table = name(change.get(TABLE_NAME));
        String alter = "ALTER TABLE " + table + " ";
        return switch (change.name()) {
            case "createTable" -> "CREATE TABLE " + table + " (" + change.children("column").map(LiquibaseScanner::column)
                .collect(Collectors.joining(", ")) + ");";
            case "dropTable" -> "DROP TABLE " + table + ";";
            case "renameTable" -> "ALTER TABLE " + name(change.get("oldTableName")) + " RENAME TO " + name(change.get("newTableName")) + ";";
            case "addColumn" -> change.children("column").map(column -> alter + "ADD COLUMN " + column(column) + ";").collect(Collectors.joining());
            case "dropColumn" -> Stream.concat(Stream.of(change.get("columnName")), change.children("column").map(column -> column.get("name")))
                .filter(column -> !column.isEmpty()).map(column -> alter + "DROP COLUMN " + name(column) + ";").collect(Collectors.joining());
            case "renameColumn" -> alter + "RENAME COLUMN " + name(change.get("oldColumnName")) + " TO " + name(change.get("newColumnName")) + ";";
            case "addPrimaryKey" -> alter + "ADD PRIMARY KEY (" + change.get("columnNames") + ");";
            case "addForeignKeyConstraint" -> "ALTER TABLE " + name(change.get("baseTableName")) + " ADD CONSTRAINT "
                + name(change.get("constraintName")) + " FOREIGN KEY (" + change.get("baseColumnNames") + ") REFERENCES "
                + name(change.get("referencedTableName")) + " (" + change.get("referencedColumnNames") + ");";
            case "dropForeignKeyConstraint" -> "ALTER TABLE " + name(change.get("baseTableName")) + " DROP CONSTRAINT "
                + name(change.get("constraintName")) + ";";
            case "sql" -> change.get("sql");
            default -> "";
        };
    }

    private static String column(Node column) {
        StringBuilder sql = new StringBuilder(name(column.get("name"))).append(' ')
            .append(column.get("type").replaceFirst("^java\\.sql\\.Types\\.", "").replaceFirst("^$", "VARCHAR"));
        if ("true".equals(column.get("autoIncrement"))) {
            sql.append(" NOT NULL");
        }
        column.children("constraints").forEach(constraints -> {
            if (constraints.get("primaryKey").equals("true")) {
                sql.append(" PRIMARY KEY");
            }
            if (constraints.get("nullable").equals("false")) {
                sql.append(" NOT NULL");
            }
            String target = constraints.get("references").isEmpty() && !constraints.get("referencedTableName").isEmpty()
                ? constraints.get("referencedTableName") + "(" + constraints.get("referencedColumnNames") + ")" : constraints.get("references");
            if (!target.isEmpty()) {
                String key = constraints.get("foreignKeyName");
                sql.append(key.isEmpty() ? "" : " CONSTRAINT " + name(key)).append(" REFERENCES ").append(target);
            }
        });
        return sql.toString();
    }

    private static String name(String written) {
        return '"' + written.substring(written.lastIndexOf('.') + 1).replaceAll("[^\\w${}]", "_") + '"';
    }

    private static Node node(XmlElement element) {
        Map<String, String> attributes = new HashMap<>(element.attributes());
        if (element.name().equals("sql")) {
            attributes.put(element.name(), element.text());
        }
        return new Node(element.name(), attributes, element.children().stream().map(LiquibaseScanner::node).toList());
    }

    private static Node yaml(String content) throws IOException {
        JsonNode root = new ObjectMapper(new YAMLFactory()).readTree(content);
        return root == null || !root.has(ROOT) ? new Node("", Map.of(), List.of()) : node(ROOT, root.get(ROOT));
    }

    /** YAML has lists such as {@code columns} and {@code changes} around elements that stand next to each other in XML. */
    private static Node node(String name, JsonNode value) {
        Map<String, String> attributes = new HashMap<>();
        List<Node> children = new ArrayList<>();
        if (value.isValueNode()) {
            attributes.put(name, value.asText());
        }
        for (JsonNode item : value.isArray() ? value : List.of(value)) {
            item.properties().forEach(entry -> {
                if (entry.getValue().isValueNode()) {
                    attributes.put(entry.getKey(), entry.getValue().asText());
                } else if (entry.getValue().isArray()) {
                    Node list = node(entry.getKey(), entry.getValue());
                    children.addAll(NOT_RUN.contains(entry.getKey()) ? List.of(list) : list.children());
                } else {
                    children.add(node(entry.getKey(), entry.getValue()));
                }
            });
        }
        return new Node(name, attributes, children);
    }
}
