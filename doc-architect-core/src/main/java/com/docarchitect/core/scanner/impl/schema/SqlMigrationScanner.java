package com.docarchitect.core.scanner.impl.schema;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractPackageDependencyScanner;
import com.docarchitect.core.scanner.base.AbstractRegexScanner;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;

import com.docarchitect.core.util.Technologies;

/**
 * Scanner for SQL migration files to extract table definitions and relationships.
 *
 * <p>This scanner parses SQL migration files (Flyway, Liquibase, golang-migrate) using
 * regex patterns to extract CREATE TABLE statements, column definitions, and foreign key
 * relationships.
 *
 * <p><b>Parsing Strategy:</b>
 * <ol>
 *   <li>Locate SQL migration files using pattern matching</li>
 *   <li>Replay CREATE, ALTER and DROP TABLE of each directory in order, see {@link SqlTables}</li>
 *   <li>Extract column definitions with data types</li>
 *   <li>Detect foreign key constraints → Relationship records</li>
 *   <li>Support multiple SQL dialects (PostgreSQL, MySQL, etc.)</li>
 * </ol>
 *
 * <p><b>Supported Migration Tools:</b>
 * <ul>
 *   <li>Flyway: {@code V1__create_users.sql}, {@code V2__add_orders.sql}</li>
 *   <li>Liquibase: {@code changelog.sql}, {@code db/changelog/*.sql}</li>
 *   <li>golang-migrate: {@code 001_create_users.up.sql}, {@code 002_add_orders.up.sql}</li>
 *   <li>Custom: Any {@code *.sql} files in migration directories</li>
 * </ul>
 *
 * <p><b>Supported SQL Constructs:</b>
 * <ul>
 *   <li>CREATE TABLE, ALTER TABLE and DROP TABLE statements, also in an exported schema such as {@code pg_dump --schema-only}</li>
 *   <li>Column definitions with types, constraints (NOT NULL, PRIMARY KEY)</li>
 *   <li>FOREIGN KEY constraints (inline and separate)</li>
 *   <li>PRIMARY KEY constraints</li>
 *   <li>Common data types across SQL dialects</li>
 * </ul>
 *
 * <p><b>Usage Example:</b>
 * <pre>{@code
 * Scanner scanner = new SqlMigrationScanner();
 * ScanContext context = new ScanContext(
 *     projectRoot,
 *     List.of(projectRoot),
 *     Map.of(),
 *     Map.of(),
 *     Map.of()
 * );
 * ScanResult result = scanner.scan(context);
 * List<DataEntity> tables = result.dataEntities();
 * List<Relationship> foreignKeys = result.relationships();
 * }</pre>
 *
 * <p><b>Example SQL Migration:</b>
 * <pre>{@code
 * CREATE TABLE users (
 *   id BIGINT PRIMARY KEY,
 *   name VARCHAR(255) NOT NULL,
 *   email VARCHAR(255)
 * );
 *
 * CREATE TABLE orders (
 *   id BIGINT PRIMARY KEY,
 *   user_id BIGINT NOT NULL,
 *   total DECIMAL(10,2),
 *   FOREIGN KEY (user_id) REFERENCES users(id)
 * );
 * }</pre>
 *
 * @see AbstractRegexScanner
 * @see DataEntity
 * @see Relationship
 * @since 1.0.0
 */
public class SqlMigrationScanner extends AbstractRegexScanner {

    // Scanner Metadata
    private static final String SCANNER_ID = "sql-migration";
    private static final String SCANNER_DISPLAY_NAME = "SQL Migration Scanner";

    // File Patterns
    private static final String PATTERN_FLYWAY_VERSIONED = "**/V*.sql";
    private static final String PATTERN_FLYWAY_REPEATABLE = "**/R__*.sql";
    private static final String PATTERN_GOLANG_MIGRATE_UP = "**/*.up.sql";
    private static final String PATTERN_LIQUIBASE_CHANGELOG = "**/changelog*.sql";
    private static final String PATTERN_MIGRATIONS_DIR = "**/migrations/*.sql";
    private static final String PATTERN_DB_DIR = "**/db/*.sql";
    private static final String PATTERN_ALL_SQL = "**/*.sql";

    private static final String SQL_EXTENSION = ".sql";
    private static final String TECHNOLOGY_SQL = "SQL";

    /** Files with a number belong to the history of a database. Others can be scripts that clean up. */
    private static final Pattern NUMBERED = Pattern.compile("^[Vv]?\\d.*");
    private static final Pattern NUMBER = Pattern.compile("\\d+");

    @Override
    public String getId() {
        return SCANNER_ID;
    }

    @Override
    public String getDisplayName() {
        return SCANNER_DISPLAY_NAME;
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.SQL, Technologies.JAVA, Technologies.GO, Technologies.PYTHON, Technologies.CSHARP, Technologies.RUBY);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of(
            PATTERN_FLYWAY_VERSIONED,     // Flyway versioned migrations
            PATTERN_FLYWAY_REPEATABLE,    // Flyway repeatable migrations
            PATTERN_GOLANG_MIGRATE_UP,    // golang-migrate up migrations
            PATTERN_LIQUIBASE_CHANGELOG,  // Liquibase
            PATTERN_MIGRATIONS_DIR,       // Generic migrations directory
            PATTERN_DB_DIR                // Generic db directory
        );
    }

    @Override
    public int getPriority() {
        return 60;
    }

    @Override
    public boolean appliesTo(ScanContext context) {
        return hasAnyFiles(context, PATTERN_ALL_SQL);
    }

    @Override
    public ScanResult scan(ScanContext context) {
        log.info("Scanning SQL migration files in: {}", context.rootPath());

        List<DataEntity> dataEntities = new ArrayList<>();
        List<Relationship> relationships = new ArrayList<>();

        // Find all SQL migration files
        List<Path> sqlFiles = context.findFiles(PATTERN_ALL_SQL)
            .filter(file -> !isUndo(file) && !hasSchema(file, context.rootPath()))
            .sorted(Comparator.comparing(SqlMigrationScanner::order)).toList();

        if (sqlFiles.isEmpty()) {
            log.warn("No SQL migration files found in project");
            return emptyResult();
        }

        // Each directory is a database of its own, because projects often have one for each kind of database
        Map<Path, SqlTables> databases = new LinkedHashMap<>();
        for (Path sqlFile : sqlFiles) {
            String name = sqlFile.getFileName().toString();
            try {
                databases.computeIfAbsent(sqlFile.getParent(), directory -> new SqlTables())
                    .run(AbstractPackageDependencyScanner.relativePath(context, sqlFile), readFileContent(sqlFile), NUMBERED.matcher(name).matches());
            } catch (IOException e) {
                log.warn("Failed to read SQL file: {} - {}", sqlFile, e.getMessage());
            }
        }
        for (SqlTables database : databases.values()) {
            database.entities().forEach(table -> addOnce(table, dataEntities));
            relationships.addAll(database.relationships(TECHNOLOGY_SQL));
        }

        relationships = relationships.stream().distinct().toList();

        log.info("Found {} tables and {} foreign key relationships across {} SQL files",
            dataEntities.size(), relationships.size(), sqlFiles.size());

        return buildSuccessResult(
            List.of(), // No components
            List.of(), // No dependencies
            List.of(), // No API endpoints
            List.of(), // No message flows
            dataEntities,
            relationships,
            List.of()  // No warnings
        );
    }

    /** Adds a table, unless it is there from another directory: for another kind of database, or as an older copy. */
    private static void addOnce(DataEntity table, List<DataEntity> tables) {
        for (int i = 0; i < tables.size(); i++) {
            if (isSame(table, tables.get(i))) {
                if (table.fields().size() > tables.get(i).fields().size()) {
                    tables.set(i, table);
                }
                return;
            }
        }
        tables.add(table);
    }

    /** Services can have different tables with the same name. Those have few columns in common. */
    private static boolean isSame(DataEntity one, DataEntity other) {
        if (!one.name().equalsIgnoreCase(other.name())) {
            return false;
        }
        Set<String> all = columns(one);
        Set<String> common = columns(other);
        int total = all.size() + common.size();
        common.retainAll(all);
        return 3 * common.size() >= total - common.size() || total == 0;
    }

    private static Set<String> columns(DataEntity table) {
        Set<String> names = new HashSet<>();
        table.fields().forEach(field -> names.add(field.name().toLowerCase(Locale.ROOT)));
        return names;
    }

    /** Files that take a migration back create the tables that it removed. */
    private static boolean isUndo(Path file) {
        return file.getFileName().toString().matches("(?i)(.*[._])?down\\.sql|U\\d.*__.*\\.sql");
    }

    /** Prisma and Diesel have the current tables in a schema. Their migrations also have the tables that are gone. */
    private static boolean hasSchema(Path file, Path root) {
        for (Path directory = file.getParent(); directory != null && directory.startsWith(root); directory = directory.getParent()) {
            if (Files.exists(directory.resolve("schema.prisma")) || Files.exists(directory.resolve("diesel.toml"))) {
                return true;
            }
        }
        return false;
    }

    /** Orders files as the migration tools do: version 2 before version 10. */
    private static String order(Path file) {
        return NUMBER.matcher(file.toString()).replaceAll(number -> "0".repeat(Math.max(0, 20 - number.group().length())) + number.group());
    }
}
