package com.docarchitect.core.scanner.impl.javascript;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractSourceScanner;
import com.docarchitect.core.scanner.base.SourceText;
import com.docarchitect.core.scanner.base.TableNames;
import com.docarchitect.core.util.Technologies;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Finds tables in models of Sequelize, made with {@code sequelize.define()} or {@code Model.init()}.
 */
public class SequelizeScanner extends AbstractSourceScanner {

    private static final Pattern DEFINE = Pattern.compile("\\.define\\s*(?:<[^(;]*>)?\\s*(\\()\\s*[\"'`]");
    private static final Pattern INIT = Pattern.compile("\\b(\\w+)\\.init\\s*(\\()\\s*\\{");
    private static final Pattern ASSOCIATION = Pattern.compile("\\b(\\w+)\\.(hasMany|hasOne|belongsTo|belongsToMany)\\s*(\\()");
    private static final Pattern TYPE = Pattern.compile("(?:\\w+\\.)?([A-Z][A-Z0-9]+)\\b.*", Pattern.DOTALL);
    private static final String ID = "id";

    private record Association(String source, String kind, String target, Map<String, String> options) {
    }

    private final List<Association> associations = new ArrayList<>();

    @Override
    public String getId() {
        return "sequelize";
    }

    @Override
    public String getDisplayName() {
        return "Sequelize Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.JAVASCRIPT, Technologies.TYPESCRIPT);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.js", "**/*.ts", "**/*.mjs", "**/*.cjs");
    }

    @Override
    protected String technology() {
        return "Sequelize";
    }

    @Override
    public ScanResult scan(ScanContext context) {
        associations.clear();
        return super.scan(context);
    }

    @Override
    protected boolean isRelevant(String content) {
        return content.contains("equelize") || content.contains("DataTypes");
    }

    @Override
    protected void read(String path, String content, Findings findings) {
        String text = SourceText.withoutComments(content);
        DEFINE.matcher(text).results().forEach(model -> {
            List<String> arguments = SourceText.arguments(text, model.start(1));
            if (arguments.size() > 1) {
                table(SourceText.literal(arguments.getFirst()).orElse(""), arguments.get(1),
                    arguments.size() > 2 ? JavaScriptObject.read(arguments.get(2)) : Map.of(), findings);
            }
        });
        INIT.matcher(text).results().forEach(model -> {
            List<String> arguments = SourceText.arguments(text, model.start(2));
            Map<String, String> options = arguments.size() > 1 ? JavaScriptObject.read(arguments.get(1)) : Map.of();
            // Other libraries have init() too
            if (arguments.size() > 1 && (arguments.get(1).contains("sequelize") || options.containsKey("modelName") || options.containsKey("tableName"))) {
                table(JavaScriptObject.text(options, "modelName").orElse(model.group(1)), arguments.getFirst(), options, findings);
            }
        });
        ASSOCIATION.matcher(text).results().forEach(link -> {
            List<String> arguments = SourceText.arguments(text, link.start(3));
            if (!arguments.isEmpty()) {
                String target = arguments.getFirst();
                associations.add(new Association(link.group(1), link.group(2), target.substring(target.lastIndexOf('.') + 1),
                    arguments.size() > 1 ? JavaScriptObject.read(arguments.get(1)) : Map.of()));
            }
        });
    }

    private static void table(String model, String attributes, Map<String, String> options, Findings findings) {
        if (model.isEmpty() || !attributes.startsWith("{")) {
            return;
        }
        String table = JavaScriptObject.text(options, "tableName")
            .orElse("true".equals(options.get("freezeTableName")) ? model : TableNames.plural(model));
        Map<String, DataEntity.Field> fields = new LinkedHashMap<>();
        List<String> primaryKey = new ArrayList<>();
        JavaScriptObject.read(attributes).forEach((name, value) -> {
            Map<String, String> column = JavaScriptObject.read(value);
            var type = TYPE.matcher(column.getOrDefault("type", value));
            if (!type.matches()) {
                return;
            }
            String field = JavaScriptObject.text(column, "field").orElse(name);
            boolean isPrimary = "true".equals(column.get("primaryKey"));
            fields.put(field, new DataEntity.Field(field, type.group(1), !isPrimary && !"false".equals(column.get("allowNull")), null));
            if (isPrimary) {
                primaryKey.add(field);
            }
            if (!column.getOrDefault("unique", "false").equals("false")) {
                findings.index(table, List.of(field), true);
            }
            reference(column).ifPresent(target -> findings.reference(table, field, target));
        });
        if (primaryKey.isEmpty()) {
            primaryKey.add(ID);
            fields.putIfAbsent(ID, new DataEntity.Field(ID, "INTEGER", false, null));
        }
        if (!"false".equals(options.get("timestamps"))) {
            boolean isSnake = "true".equals(options.get("underscored"));
            List.of(isSnake ? "created_at" : "createdAt", isSnake ? "updated_at" : "updatedAt")
                .forEach(name -> fields.putIfAbsent(name, new DataEntity.Field(name, "DATE", false, null)));
        }
        JavaScriptObject.list(options.getOrDefault("indexes", "")).stream().map(JavaScriptObject::read).forEach(index ->
            findings.index(table, JavaScriptObject.list(index.getOrDefault("fields", "")).stream().flatMap(name -> SourceText.literal(name).stream()).toList(),
                "true".equals(index.get("unique"))));
        findings.table(table, model, "table", List.copyOf(fields.values()), String.join(", ", primaryKey), "Sequelize model: " + model);
    }

    private static Optional<String> reference(Map<String, String> column) {
        String references = column.get("references");
        return Optional.ofNullable(references == null ? null : JavaScriptObject.read(references).get("model"))
            .map(model -> JavaScriptObject.text(JavaScriptObject.read(model), "tableName").or(() -> SourceText.literal(model)).orElse(model));
    }

    @Override
    protected void finish(Findings findings) {
        for (Association association : associations) {
            Optional<String> source = findings.tableOf(association.source());
            Optional<String> target = findings.tableOf(association.target());
            if (source.isEmpty() || target.isEmpty()) {
                continue;
            }
            String key = association.options().getOrDefault("foreignKey", "");
            String named = SourceText.literal(key).or(() -> JavaScriptObject.text(JavaScriptObject.read(key), "name")).orElse(null);
            switch (association.kind()) {
                case "belongsTo" -> findings.reference(source.get(), named != null ? named : lower(association.target()) + "Id", target.get());
                case "belongsToMany" -> {
                    String through = association.options().getOrDefault("through", "");
                    String between = SourceText.literal(through).orElse(through.substring(through.lastIndexOf('.') + 1));
                    String column = named != null ? named : lower(association.source()) + "Id";
                    if (!between.isBlank()) {
                        if (findings.tableOf(between).isEmpty() && SourceText.literal(through).isPresent()) {
                            findings.table(between, between, "table", List.of(), null, "Connects " + source.get() + " and " + target.get());
                        }
                        findings.tableOf(between).ifPresent(table -> findings.reference(table, column, source.get()));
                    }
                }
                default -> findings.reference(target.get(), named != null ? named : lower(association.source()) + "Id", source.get());
            }
        }
    }

    private static String lower(String name) {
        return name.isEmpty() ? name : Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }
}
