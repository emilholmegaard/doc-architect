package com.docarchitect.core.scanner.impl.python;

import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractScanner;
import com.docarchitect.core.scanner.base.SourceText;
import com.docarchitect.core.scanner.impl.schema.SqlMigrations;
import com.docarchitect.core.util.Technologies;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds tables in migrations of Alembic, which most projects with SQLAlchemy use. Each migration names the one before it.
 */
public class AlembicMigrationScanner extends AbstractScanner {

    private static final Pattern REVISION = Pattern.compile("(?m)^revision\\s*(?::[^=\\n]+)?=\\s*[\"']([^\"']+)");
    private static final Pattern PREVIOUS = Pattern.compile("(?m)^down_revision\\s*(?::[^=\\n]+)?=\\s*(.+(?:\\n\\s+.+)*)");
    private static final Pattern TEXT = Pattern.compile("[\"']([^\"']+)[\"']");
    private static final Pattern DOWN = Pattern.compile("(?m)^(?:async\\s+)?def\\s+downgrade\\b.*", Pattern.DOTALL);
    private static final Pattern CALL = Pattern.compile("^(?:\\w+\\s*=\\s*)?(\\w+)\\.(\\w+)\\s*(\\()");
    private static final Pattern BATCH = Pattern.compile("^with\\s+op\\.batch_alter_table\\s*(\\().*\\bas\\s+(\\w+)\\s*:$", Pattern.DOTALL);
    private static final Pattern COLUMN = Pattern.compile("^(?:\\w+\\.)?Column\\s*\\(", Pattern.DOTALL);
    private static final Pattern FOREIGN_KEY = Pattern.compile("(?:\\w+\\.)?ForeignKey\\s*\\(\\s*[\"']([\\w.]+)\\.(\\w+)[\"']");

    private record Revision(List<String> previous) {
    }

    @Override
    public String getId() {
        return "alembic-migration";
    }

    @Override
    public String getDisplayName() {
        return "Alembic Migration Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.PYTHON);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/versions/**/*.py");
    }

    @Override
    public int getPriority() {
        return 61;
    }

    @Override
    public boolean appliesTo(ScanContext context) {
        return hasAnyFiles(context, "**/versions/**/*.py");
    }

    @Override
    public ScanResult scan(ScanContext context) {
        Map<String, Revision> revisions = new HashMap<>();
        Map<Path, String> ids = new HashMap<>();
        SqlMigrations migrations = new SqlMigrations(context);
        context.findFiles("**/versions/**/*.py").forEach(file -> migrations.add(file, content -> {
            if (!content.contains("alembic")) {
                return "";
            }
            Matcher revision = REVISION.matcher(content);
            if (revision.find()) {
                Matcher previous = PREVIOUS.matcher(content);
                ids.put(file, revision.group(1));
                revisions.put(revision.group(1), new Revision(previous.find()
                    ? TEXT.matcher(previous.group(1)).results().map(id -> id.group(1)).toList() : List.of()));
            }
            return sql(DOWN.matcher(content).replaceFirst(""));
        }));
        Map<String, Integer> depths = new HashMap<>();
        revisions.keySet().forEach(id -> depth(id, revisions, depths, new HashSet<>()));
        Comparator<Path> order = Comparator.<Path>comparingInt(file -> depths.getOrDefault(ids.get(file), 0)).thenComparing(Path::toString);
        return buildSuccessResult(List.of(), List.of(), List.of(), List.of(), migrations.entities(order), migrations.relationships(order), List.of());
    }

    /** Walks back without recursion for each step, because projects can have thousands of migrations. */
    private static void depth(String id, Map<String, Revision> revisions, Map<String, Integer> depths, Set<String> open) {
        List<String> todo = new ArrayList<>(List.of(id));
        while (!todo.isEmpty()) {
            String current = todo.getLast();
            List<String> previous = revisions.containsKey(current) ? revisions.get(current).previous() : List.of();
            List<String> unknown = previous.stream().filter(other -> !depths.containsKey(other) && !open.contains(other)).toList();
            if (unknown.isEmpty() || !open.add(current)) {
                depths.put(current, previous.stream().mapToInt(other -> depths.getOrDefault(other, 0)).max().orElse(0) + 1);
                open.add(current);
                todo.removeLast();
            } else {
                todo.addAll(unknown);
            }
        }
    }

    private static String sql(String content) {
        StringBuilder sql = new StringBuilder();
        Map<String, String> batches = new HashMap<>();
        for (String statement : PythonClasses.statements(content)) {
            Matcher batch = BATCH.matcher(statement);
            Matcher call = CALL.matcher(statement);
            if (batch.find()) {
                SourceText.arguments(statement, batch.start(1)).stream().findFirst().flatMap(SourceText::literal)
                    .ifPresent(table -> batches.put(batch.group(2), table));
            } else if (call.find() && (call.group(1).equals("op") || batches.containsKey(call.group(1)))) {
                List<String> arguments = new ArrayList<>(SourceText.arguments(statement, call.start(3)));
                String table = batches.get(call.group(1));
                if (table != null) {
                    // The same calls as on "op", but without the name of the table
                    arguments.add(Set.of("create_index", "create_unique_constraint", "create_foreign_key").contains(call.group(2)) ? Math.min(1, arguments.size()) : 0, '"' + table + '"');
                }
                run(call.group(2), arguments, sql);
            }
        }
        return sql.toString();
    }

    private static void run(String operation, List<String> arguments, StringBuilder sql) {
        String first = text(arguments, 0).orElse(null);
        String second = text(arguments, 1).orElse(null);
        if (first == null) {
            return;
        }
        String alter = "ALTER TABLE " + first + " ";
        switch (operation) {
            case "create_table" -> sql.append("CREATE TABLE ").append(first).append(" (").append(String.join(", ",
                arguments.stream().skip(1).flatMap(argument -> part(argument).stream()).toList())).append(");\n");
            case "add_column" -> arguments.stream().skip(1).findFirst().flatMap(AlembicMigrationScanner::part)
                .ifPresent(column -> sql.append(alter).append("ADD ").append(column).append(";\n"));
            case "drop_column" -> sql.append(alter).append("DROP COLUMN ").append(second).append(";\n");
            case "drop_table" -> sql.append("DROP TABLE ").append(first).append(";\n");
            case "rename_table" -> sql.append(alter).append("RENAME TO ").append(second).append(";\n");
            case "alter_column" -> named(arguments, "new_column_name").flatMap(SourceText::literal)
                .ifPresent(name -> sql.append(alter).append("RENAME COLUMN ").append(second).append(" TO ").append(name).append(";\n"));
            case "create_index", "create_unique_constraint" -> {
                boolean isUnique = operation.equals("create_unique_constraint") || named(arguments, "unique").filter("True"::equals).isPresent();
                if (second != null && arguments.size() > 2) {
                    sql.append("CREATE ").append(isUnique ? "UNIQUE " : "").append("INDEX ON ").append(second).append(" (").append(names(arguments.get(2))).append(");\n");
                }
            }
            case "create_foreign_key" -> {
                if (second != null && arguments.size() > 4) {
                    sql.append("ALTER TABLE ").append(second).append(" ADD CONSTRAINT ").append(first).append(" FOREIGN KEY (").append(names(arguments.get(3)))
                        .append(") REFERENCES ").append(text(arguments, 2).orElse("")).append(" (").append(names(arguments.get(4))).append(");\n");
                }
            }
            case "execute" -> sql.append(first).append(";\n");
            default -> { }
        }
    }

    private static Optional<String> part(String argument) {
        int open = argument.indexOf('(');
        if (open < 0) {
            return Optional.empty();
        }
        List<String> arguments = SourceText.arguments(argument, open);
        String kind = argument.substring(argument.lastIndexOf('.', open) + 1, open).strip();
        if (COLUMN.matcher(argument).find()) {
            return text(arguments, 0).map(name -> {
                String type = arguments.size() > 1 && !arguments.get(1).contains("ForeignKey(") ? arguments.get(1).replaceAll("\\(.*", "").replaceAll(".*\\.", "") : "INTEGER";
                Matcher key = FOREIGN_KEY.matcher(argument);
                return '"' + name + "\" " + type + (named(arguments, "nullable").filter("False"::equals).isPresent() ? " NOT NULL" : "")
                    + (named(arguments, "primary_key").filter("True"::equals).isPresent() ? " PRIMARY KEY" : "")
                    + (named(arguments, "unique").filter("True"::equals).isPresent() ? " UNIQUE" : "")
                    + (key.find() ? " REFERENCES " + key.group(1) + " (" + key.group(2) + ")" : "");
            });
        }
        String columns = String.join(", ", arguments.stream().flatMap(name -> SourceText.literal(name).stream()).toList());
        return switch (kind) {
            case "PrimaryKeyConstraint" -> Optional.of("PRIMARY KEY (" + columns + ")");
            case "UniqueConstraint" -> Optional.of("UNIQUE (" + columns + ")");
            case "ForeignKeyConstraint" -> arguments.size() < 2 ? Optional.empty() : TEXT.matcher(arguments.get(1)).results().map(target -> target.group(1))
                .filter(target -> target.contains(".")).findFirst().map(target -> "FOREIGN KEY (" + names(arguments.get(0)) + ") REFERENCES "
                    + target.substring(0, target.lastIndexOf('.')) + " (" + target.substring(target.lastIndexOf('.') + 1) + ")");
            default -> Optional.empty();
        };
    }

    private static String names(String list) {
        return String.join(", ", TEXT.matcher(list).results().map(name -> name.group(1)).toList());
    }

    private static Optional<String> text(List<String> arguments, int index) {
        if (index >= arguments.size()) {
            return Optional.empty();
        }
        // op.f("ix_orders") is a name that is used as it is
        return SourceText.literal(arguments.get(index).replaceAll("^op\\.f\\((.*)\\)$", "$1"));
    }

    private static Optional<String> named(List<String> arguments, String name) {
        return arguments.stream().filter(argument -> argument.matches("(?s)" + name + "\\s*=.*")).map(argument -> argument.substring(argument.indexOf('=') + 1).strip()).findFirst();
    }
}
