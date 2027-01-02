package com.docarchitect.core.scanner.impl.schema;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.base.AbstractPackageDependencyScanner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.UnaryOperator;

/**
 * Migrations in a programming language. A scanner translates each one to SQL, and they run in order to get the current tables.
 * Each directory is a database of its own.
 */
public final class SqlMigrations {

    private static final Logger log = LoggerFactory.getLogger(SqlMigrations.class);

    private final ScanContext context;
    private final Map<Path, List<Migration>> directories = new TreeMap<>();

    private record Migration(Path file, String sql) {
    }

    /**
     * Creates an empty list.
     *
     * @param context project
     */
    public SqlMigrations(ScanContext context) {
        this.context = context;
    }

    /**
     * Reads a migration. Those of a directory run in the order of their names.
     *
     * @param file file with the migration
     * @param translator returns the SQL for the text of a file, or an empty text if it isn't a migration
     */
    public void add(Path file, UnaryOperator<String> translator) {
        try {
            String sql = translator.apply(Files.readString(file));
            if (!sql.isBlank()) {
                directories.computeIfAbsent(file.getParent(), key -> new ArrayList<>()).add(new Migration(file, sql));
            }
        } catch (IOException | RuntimeException e) {
            log.warn("Failed to read migration {}: {}", file, e.toString());
        }
    }

    private List<SqlTables> databases(Comparator<Path> order) {
        return directories.values().stream().map(migrations -> {
            SqlTables tables = new SqlTables();
            migrations.stream().sorted(Comparator.comparing(Migration::file, order)).forEach(migration ->
                tables.run(AbstractPackageDependencyScanner.relativePath(context, migration.file()), migration.sql(), true));
            return tables;
        }).toList();
    }

    private static final Comparator<Path> BY_NAME = Comparator.comparing(file -> file.getFileName().toString());

    /**
     * Returns the tables that are left after all migrations.
     *
     * @return tables of all databases
     */
    public List<DataEntity> entities() {
        return entities(BY_NAME);
    }

    /**
     * Returns the tables that are left after all migrations.
     *
     * @param order order of the migrations
     * @return tables of all databases
     */
    public List<DataEntity> entities(Comparator<Path> order) {
        return databases(order).stream().flatMap(tables -> tables.entities().stream()).toList();
    }

    /**
     * Returns the foreign keys that are left after all migrations.
     *
     * @return relationships of all databases
     */
    public List<Relationship> relationships() {
        return relationships(BY_NAME);
    }

    /**
     * Returns the foreign keys that are left after all migrations.
     *
     * @param order order of the migrations
     * @return relationships of all databases
     */
    public List<Relationship> relationships(Comparator<Path> order) {
        return databases(order).stream().flatMap(tables -> tables.relationships("SQL").stream()).distinct().toList();
    }
}
