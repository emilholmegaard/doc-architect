package com.docarchitect.core.scanner.impl.php;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.scanner.ApplicabilityStrategies;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractPackageDependencyScanner;
import com.docarchitect.core.scanner.ScannerApplicabilityStrategy;
import com.docarchitect.core.scanner.base.AbstractRegexScanner;
import com.docarchitect.core.scanner.impl.schema.SqlTables;
import com.docarchitect.core.util.Technologies;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds tables, columns and foreign keys in Laravel migrations.
 *
 * <p>It translates each call to SQL and runs the result like a SQL migration, so later files can change what earlier files
 * created. Models only say which columns they use. Migrations have all of them, and the real keys:</p>
 * <pre>{@code
 * Schema::create('orders', function (Blueprint $table) {
 *     $table->id();
 *     $table->foreignId('user_id')->constrained();
 *     $table->string('status')->nullable();
 * });
 * }</pre>
 *
 * @see SqlTables
 */
public class LaravelMigrationScanner extends AbstractRegexScanner {

    private static final String PHP_FILES = "**/*.php";
    private static final Pattern MIGRATION_PATH = Pattern.compile(".*/migrations/(?:.+/)?[^/]+\\.php", Pattern.CASE_INSENSITIVE);
    private static final Pattern MODEL = Pattern.compile("\\bclass\\s+(\\w+)\\s+extends\\s");
    private static final Pattern UNDO = Pattern.compile("\\bfunction\\s+down\\s*\\(.*", Pattern.DOTALL);
    private static final Pattern SCHEMA = Pattern.compile("(?<!\\w)Schema::(?=\\w)");
    private static final Pattern BLUEPRINT = Pattern.compile("(?<=[;{}\\s])\\$table\\s*->\\s*(?=\\w)");
    private static final Pattern CLASS = Pattern.compile("(\\w+)::class");
    private static final Map<String, String> TYPES = Map.ofEntries(Map.entry("string", "VARCHAR(255)"), Map.entry("char", "CHAR(255)"),
        Map.entry("integer", "INTEGER"), Map.entry("unsignedInteger", "INTEGER"), Map.entry("bigInteger", "BIGINT"),
        Map.entry("unsignedBigInteger", "BIGINT"), Map.entry("foreignId", "BIGINT"), Map.entry("foreignUuid", "UUID"),
        Map.entry("foreignUlid", "CHAR(26)"), Map.entry("dateTime", "DATETIME"), Map.entry("timestampTz", "TIMESTAMP"),
        Map.entry("unsignedTinyInteger", "TINYINT"), Map.entry("tinyInteger", "TINYINT"), Map.entry("unsignedSmallInteger", "SMALLINT"),
        Map.entry("smallInteger", "SMALLINT"), Map.entry("enum", "ENUM"), Map.entry("jsonb", "JSONB"));
    private static final Set<String> INCREMENTS =
        Set.of("id", "increments", "bigIncrements", "mediumIncrements", "smallIncrements", "tinyIncrements");
    private static final Set<String> TIMES = Set.of("timestamps", "timestampsTz", "nullableTimestamps", "datetimes");
    /** Calls that don't add a column. */
    private static final Pattern OTHER = Pattern.compile(
        "index|unique|fullText|rawIndex|spatialIndex|vectorIndex|drop\\w*|rename\\w*|engine|charset|collation|comment|temporary|innoDb|after");

    @Override
    public String getId() {
        return "laravel-migration";
    }

    @Override
    public String getDisplayName() {
        return "Laravel Migration Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.PHP);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/migrations/**/*.php");
    }

    @Override
    public int getPriority() {
        return 61;
    }

    @Override
    public ScannerApplicabilityStrategy getApplicabilityStrategy() {
        return ApplicabilityStrategies.hasPhpFiles();
    }

    @Override
    public ScanResult scan(ScanContext context) {
        Map<Path, List<Path>> migrations = new TreeMap<>();
        Map<String, String> tablesByModel = new HashMap<>();
        context.findFiles(PHP_FILES).forEach(file -> {
            if (MIGRATION_PATH.matcher(file.toString().replace('\\', '/')).matches()) {
                migrations.computeIfAbsent(file.getParent(), key -> new ArrayList<>()).add(file);
            } else {
                readModel(file, tablesByModel);
            }
        });

        List<DataEntity> entities = new ArrayList<>();
        List<Relationship> relationships = new ArrayList<>();
        migrations.values().forEach(files -> {
            SqlTables tables = new SqlTables();
            files.stream().sorted(Comparator.comparing(file -> file.getFileName().toString())).forEach(file -> {
                try {
                    String content = PhpArray.withoutComments(readFileContent(file));
                    if (content.contains("Schema::")) {
                        tables.run(AbstractPackageDependencyScanner.relativePath(context, file), sql(content, tablesByModel), true);
                    }
                } catch (IOException | RuntimeException e) {
                    log.warn("Failed to read migration {}: {}", file, e.toString());
                }
            });
            entities.addAll(tables.entities());
            relationships.addAll(tables.relationships("SQL"));
        });
        log.info("Found {} tables in Laravel migrations", entities.size());
        return buildSuccessResult(List.of(), List.of(), List.of(), List.of(), entities, relationships, List.of());
    }

    private void readModel(Path file, Map<String, String> tablesByModel) {
        try {
            String content = readFileContent(file);
            Matcher model = MODEL.matcher(content);
            if (model.find()) {
                EloquentModelScanner.tableName(content).ifPresent(table -> tablesByModel.putIfAbsent(model.group(1), table));
            }
        } catch (IOException e) {
            log.debug("Failed to read {}: {}", file, e.getMessage());
        }
    }

    /** Translates the part of a migration that goes forward. */
    private static String sql(String content, Map<String, String> tablesByModel) {
        String code = UNDO.matcher(content).replaceFirst("");
        StringBuilder sql = new StringBuilder();
        SCHEMA.matcher(code).results().forEach(start -> {
            for (PhpCalls.Call call : PhpCalls.read(code, start.end()).calls()) {
                String table = call.text(0).filter(name -> name.matches("[\\w.]+")).orElse(null);
                if (table == null) {
                    continue;
                }
                String alter = "ALTER TABLE " + table + " ";
                switch (call.name()) {
                    case "create" -> {
                        String body = code.substring(call.open(), call.close());
                        sql.append("CREATE TABLE ").append(table).append(" (").append(String.join(", ", columns(body, tablesByModel))).append(");\n");
                        indexes(body, table, sql);
                    }
                    case "table" -> {
                        String body = code.substring(call.open(), call.close());
                        columns(body, tablesByModel).forEach(column -> sql.append(alter).append("ADD ").append(column).append(";\n"));
                        indexes(body, table, sql);
                        changes(body).forEach(change -> sql.append(alter).append(change).append(";\n"));
                    }
                    case "rename" -> call.text(1).ifPresent(name -> sql.append(alter).append("RENAME TO ").append(name).append(";\n"));
                    case "drop", "dropIfExists" -> sql.append("DROP TABLE ").append(table).append(";\n");
                    default -> { }
                }
            }
        });
        return sql.toString();
    }

    private static List<PhpCalls> statements(String body) {
        return BLUEPRINT.matcher(body).results().map(start -> PhpCalls.read(body, start.end()))
            .filter(calls -> !calls.calls().isEmpty()).toList();
    }

    private static void indexes(String body, String table, StringBuilder sql) {
        for (PhpCalls calls : statements(body)) {
            PhpCalls.Call call = calls.calls().getFirst();
            boolean isOwn = call.name().equals("unique") || call.name().equals("index");
            boolean isUnique = isOwn ? call.name().equals("unique") : calls.call("unique").isPresent();
            if (!call.arguments().isEmpty() && (isOwn || isUnique || calls.call("index").isPresent())) {
                List<String> names = TEXTS.matcher(call.arguments().getFirst()).results().map(name -> name.group(1)).toList();
                if (!names.isEmpty()) {
                    sql.append("CREATE ").append(isUnique ? "UNIQUE " : "").append("INDEX ON ").append(table).append(" (")
                        .append(String.join(", ", isOwn ? names : names.subList(0, 1))).append(");\n");
                }
            }
        }
    }

    private static List<String> changes(String body) {
        List<String> changes = new ArrayList<>();
        for (PhpCalls calls : statements(body)) {
            PhpCalls.Call call = calls.calls().getFirst();
            List<String> names = call.texts();
            switch (call.name()) {
                case "renameColumn" -> changes.add("RENAME COLUMN \"" + names.getFirst() + "\" TO \"" + names.getLast() + "\"");
                case "dropColumn", "dropConstrainedForeignId" -> names.forEach(name -> changes.add("DROP COLUMN \"" + name + "\""));
                case "dropConstrainedForeignIdFor" -> CLASS.matcher(call.arguments().getFirst()).results().forEach(type ->
                    changes.add("DROP COLUMN \"" + call.text(1).orElse(PhpNames.snake(type.group(1)) + "_id") + "\""));
                case "dropSoftDeletes" -> changes.add("DROP COLUMN \"deleted_at\"");
                case "dropTimestamps" -> changes.addAll(List.of("DROP COLUMN \"created_at\"", "DROP COLUMN \"updated_at\""));
                default -> { }
            }
        }
        return changes;
    }

    private static List<String> columns(String body, Map<String, String> tablesByModel) {
        List<String> columns = new ArrayList<>();
        for (PhpCalls calls : statements(body)) {
            PhpCalls.Call call = calls.calls().getFirst();
            String method = call.name();
            if (calls.call("change").isPresent()) {
                continue;
            }
            if (TIMES.contains(method)) {
                columns.addAll(List.of("\"created_at\" TIMESTAMP", "\"updated_at\" TIMESTAMP"));
            } else if (method.startsWith("softDeletes")) {
                columns.add("\"" + call.text(0).orElse("deleted_at") + "\" TIMESTAMP");
            } else if (method.equals("rememberToken")) {
                columns.add("\"remember_token\" VARCHAR(100)");
            } else if (method.toLowerCase(Locale.ROOT).endsWith("morphs")) {
                String isRequired = method.startsWith("nullable") ? "" : " NOT NULL";
                call.text(0).ifPresent(name -> columns.addAll(List.of(
                    "\"" + name + "_type\" VARCHAR(255)" + isRequired, "\"" + name + "_id\" BIGINT" + isRequired)));
            } else if (method.equals("primary")) {
                columns.add("PRIMARY KEY (" + String.join(", ", TEXTS.matcher(call.arguments().getFirst()).results()
                    .map(name -> name.group(1)).toList()) + ")");
            } else if (method.equals("foreign")) {
                target(calls, null).ifPresent(target -> TEXTS.matcher(call.arguments().getFirst()).results()
                    .forEach(name -> columns.add("FOREIGN KEY (" + name.group(1) + ") " + target)));
            } else if (!OTHER.matcher(method).matches()) {
                column(calls, tablesByModel).ifPresent(columns::add);
            }
        }
        return columns;
    }

    private static final Pattern TEXTS = Pattern.compile("['\"](\\w+)['\"]");

    private static Optional<String> column(PhpCalls calls, Map<String, String> tablesByModel) {
        PhpCalls.Call call = calls.calls().getFirst();
        String method = call.name();
        String name = call.text(0).orElse(null);
        String type = TYPES.getOrDefault(method, method.toUpperCase(Locale.ROOT));
        String target = name == null ? null : PhpNames.plural(name.replaceFirst("_(?:id|uuid|ulid)$", ""));
        if (INCREMENTS.contains(method)) {
            return Optional.of("\"" + (name == null ? "id" : name) + "\" BIGINT PRIMARY KEY");
        }
        if (method.equals("foreignIdFor")) {
            Matcher model = CLASS.matcher(call.arguments().isEmpty() ? "" : call.arguments().getFirst());
            if (!model.find()) {
                return Optional.empty();
            }
            name = call.text(1).orElse(PhpNames.snake(model.group(1)) + "_id");
            type = "BIGINT";
            target = tablesByModel.getOrDefault(model.group(1), PhpNames.tableOf(model.group(1)));
        } else if (method.equals("addColumn")) {
            type = call.text(0).orElse("UNKNOWN").toUpperCase(Locale.ROOT);
            name = call.text(1).orElse(null);
        } else if (name == null && Set.of("uuid", "ulid").contains(method)) {
            name = method;
        }
        if (name == null || !name.matches("\\w+")) {
            return Optional.empty();
        }
        String rest = calls.call("primary").isPresent() ? " PRIMARY KEY" : calls.call("nullable").isPresent() ? "" : " NOT NULL";
        return Optional.of("\"" + name + "\" " + type + rest + target(calls, target).map(key -> " " + key).orElse(""));
    }

    /** Returns the reference to another table, if the database has a key. */
    private static Optional<String> target(PhpCalls calls, String usual) {
        Optional<PhpCalls.Call> constrained = calls.call("constrained");
        if (constrained.isPresent() && usual != null) {
            return Optional.of("REFERENCES " + constrained.get().text(0).orElse(usual)
                + "(" + constrained.get().text(1).orElse("id") + ")");
        }
        return calls.call("on").flatMap(on -> on.text(0)).map(table -> "REFERENCES " + table
            + "(" + calls.call("references").flatMap(key -> key.text(0)).orElse("id") + ")");
    }
}
