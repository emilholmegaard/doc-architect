package com.docarchitect.core.scanner.impl.javascript;

import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractScanner;
import com.docarchitect.core.scanner.base.CallChain;
import com.docarchitect.core.scanner.base.SourceText;
import com.docarchitect.core.scanner.impl.schema.SqlMigrations;
import com.docarchitect.core.util.Technologies;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds tables in migrations of Knex, which Objection and Bookshelf use too. The migrations run in the order of their names.
 */
public class KnexMigrationScanner extends AbstractScanner {

    private static final Pattern DOWN = Pattern.compile("(?:exports\\.down|\\bdown\\s*=|function\\s+down\\s*\\().*", Pattern.DOTALL);
    private static final Pattern UP = Pattern.compile("exports\\.up|\\bup\\s*=|function\\s+up\\s*\\(");
    private static final Pattern TABLE = Pattern.compile("\\.\\s*(createTable(?:IfNotExists)?|alterTable|table|dropTable(?:IfExists)?|renameTable)\\s*(\\()\\s*[\"'`]");
    private static final Pattern RAW = Pattern.compile("\\.\\s*raw\\s*(\\()");
    private static final Pattern PARAMETER = Pattern.compile("^(?:async\\s+)?(?:function\\s*\\w*\\s*)?\\(?\\s*(\\w+)");
    private static final Set<String> INCREMENTS = Set.of("increments", "bigIncrements");
    private static final Set<String> NOT_COLUMNS = Set.of("index", "foreign", "primary", "unique", "engine", "charset", "collate", "comment", "inherits",
        "setNullable", "dropNullable", "check", "queryContext");

    @Override
    public String getId() {
        return "knex-migration";
    }

    @Override
    public String getDisplayName() {
        return "Knex Migration Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.JAVASCRIPT, Technologies.TYPESCRIPT);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*migrations/**/*.js", "**/*migrations/**/*.ts", "**/*migrations/**/*.cjs", "**/*migrations/**/*.mjs");
    }

    @Override
    public int getPriority() {
        return 61;
    }

    @Override
    public boolean appliesTo(ScanContext context) {
        return hasAnyFiles(context, getSupportedFilePatterns().toArray(String[]::new));
    }

    @Override
    public ScanResult scan(ScanContext context) {
        SqlMigrations migrations = new SqlMigrations(context);
        getSupportedFilePatterns().stream().flatMap(context::findFiles).distinct().forEach(file ->
            migrations.add(file, content -> content.contains("createTable") || content.contains("knex") ? sql(content) : ""));
        return buildSuccessResult(List.of(), List.of(), List.of(), List.of(), migrations.entities(), migrations.relationships(), List.of());
    }

    private static String sql(String content) {
        String text = SourceText.withoutComments(content);
        Matcher up = UP.matcher(text);
        String code = up.find() ? DOWN.matcher(text.substring(up.start())).replaceFirst("") : text;
        StringBuilder sql = new StringBuilder();
        Matcher call = TABLE.matcher(code);
        while (call.find()) {
            List<String> arguments = SourceText.arguments(code, call.start(2));
            String table = arguments.isEmpty() ? null : SourceText.literal(arguments.getFirst()).filter(name -> name.matches("[\\w.]+")).orElse(null);
            if (table == null) {
                continue;
            }
            String alter = "ALTER TABLE " + table + " ";
            String body = arguments.size() > 1 ? arguments.get(1) : "";
            switch (call.group(1)) {
                case "createTable", "createTableIfNotExists" -> {
                    sql.append("CREATE TABLE ").append(table).append(" (").append(String.join(", ", parts(body, table, true, new StringBuilder()))).append(");\n");
                    parts(body, table, false, sql);
                }
                case "dropTable", "dropTableIfExists" -> sql.append("DROP TABLE ").append(table).append(";\n");
                case "renameTable" -> SourceText.literal(body).ifPresent(name -> sql.append(alter).append("RENAME TO ").append(name).append(";\n"));
                default -> parts(body, table, false, sql).forEach(part -> sql.append(alter).append(part.startsWith("DROP") || part.startsWith("RENAME") ? "" : "ADD ").append(part).append(";\n"));
            }
        }
        RAW.matcher(code).results().map(raw -> SourceText.arguments(code, raw.start(1))).filter(arguments -> !arguments.isEmpty())
            .forEach(arguments -> SourceText.literal(arguments.getFirst()).ifPresent(text1 -> sql.append(text1).append(";\n")));
        return sql.toString();
    }

    /** Returns columns and keys, and writes the indexes. */
    private static List<String> parts(String body, String table, boolean isNew, StringBuilder indexes) {
        Matcher parameter = PARAMETER.matcher(body);
        List<String> parts = new ArrayList<>();
        if (!parameter.find()) {
            return parts;
        }
        Matcher statement = Pattern.compile("(?<![\\w.])" + Pattern.quote(parameter.group(1)) + "\\s*\\.\\s*(?=\\w)").matcher(body);
        int position = 0;
        while (statement.find(position)) {
            CallChain chain = CallChain.read(body, statement.end());
            position = Math.max(chain.end(), statement.end());
            if (!chain.calls().isEmpty()) {
                part(chain, table, parts, indexes);
            }
        }
        return isNew ? parts.stream().filter(part -> !part.startsWith("DROP")).toList() : parts;
    }

    private static void part(CallChain chain, String table, List<String> parts, StringBuilder indexes) {
        CallChain.Call call = chain.calls().getFirst();
        List<String> names = names(call);
        String method = call.name();
        String target = target(chain);
        if (INCREMENTS.contains(method)) {
            parts.add("\"" + (names.isEmpty() ? "id" : names.getFirst()) + "\" " + (method.startsWith("big") ? "BIGINT" : "INTEGER") + " PRIMARY KEY");
        } else if (method.equals("timestamps")) {
            parts.addAll(List.of("\"created_at\" TIMESTAMP", "\"updated_at\" TIMESTAMP"));
        } else if (method.equals("dropTimestamps")) {
            parts.addAll(List.of("DROP COLUMN \"created_at\"", "DROP COLUMN \"updated_at\""));
        } else if (names.isEmpty()) {
            return;
        } else if (method.equals("dropColumn") || method.equals("dropColumns")) {
            call.arguments().forEach(argument -> SourceText.literal(argument).ifPresent(name -> parts.add("DROP COLUMN \"" + name + "\"")));
        } else if (method.equals("renameColumn") && call.text(1).isPresent()) {
            parts.add("RENAME COLUMN \"" + names.getFirst() + "\" TO \"" + call.text(1).get() + "\"");
        } else if (method.equals("foreign") && target != null) {
            parts.add("FOREIGN KEY (" + String.join(", ", names) + ")" + target);
        } else if (method.equals("primary")) {
            parts.add("PRIMARY KEY (" + String.join(", ", names) + ")");
        } else if (method.equals("unique") || method.equals("index")) {
            index(table, names, method.equals("unique"), indexes);
        } else if (!NOT_COLUMNS.contains(method) && !method.startsWith("drop") && chain.call("alter").isEmpty()) {
            String type = method.equals("specificType") ? call.text(1).orElse("TEXT") : method;
            parts.add("\"" + names.getFirst() + "\" " + type + (chain.call("notNullable").isPresent() || chain.call("notNull").isPresent() ? " NOT NULL" : "")
                + (chain.call("primary").isPresent() ? " PRIMARY KEY" : "") + (target == null ? "" : target));
            if (chain.call("unique").isPresent() || chain.call("index").isPresent()) {
                index(table, names.subList(0, 1), chain.call("unique").isPresent(), indexes);
            }
        }
    }

    private static void index(String table, List<String> names, boolean unique, StringBuilder sql) {
        sql.append("CREATE ").append(unique ? "UNIQUE " : "").append("INDEX ON ").append(table).append(" (").append(String.join(", ", names)).append(");\n");
    }

    /** Returns the table of {@code references('id').inTable('users')}, or of {@code references('users.id')}. */
    private static String target(CallChain chain) {
        String column = chain.call("references").map(KnexMigrationScanner::names).filter(names -> !names.isEmpty()).map(List::getFirst).orElse(null);
        String table = chain.call("inTable").flatMap(call -> call.text(0)).orElse(null);
        if (table == null && column != null && column.contains(".")) {
            table = column.substring(0, column.lastIndexOf('.'));
            column = column.substring(column.lastIndexOf('.') + 1);
        }
        return table == null ? null : " REFERENCES " + table + (column == null ? "" : " (" + column + ")");
    }

    private static List<String> names(CallChain.Call call) {
        if (call.arguments().isEmpty()) {
            return List.of();
        }
        String first = call.arguments().getFirst();
        return first.startsWith("[") ? JavaScriptObject.list(first).stream().flatMap(name -> SourceText.literal(name).stream()).toList()
            : SourceText.literal(first).map(List::of).orElse(List.of());
    }
}
