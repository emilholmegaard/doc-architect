package com.docarchitect.core.scanner.impl.ruby;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractSourceScanner;
import com.docarchitect.core.util.Technologies;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Finds the tables of Rails applications in {@code db/schema.rb}, and how they belong together in the models.
 */
public class RailsSchemaScanner extends AbstractSourceScanner {

    private static final Pattern TABLE = Pattern.compile(
        "^\\s*create_table\\s+[\"':]([\\w.]+)[\"']?(.*?)\\bdo\\s*\\|\\w+\\|(.*?)^\\s*end\\b", Pattern.MULTILINE | Pattern.DOTALL);
    private static final Pattern COLUMN = Pattern.compile("^\\s*t\\.(\\w+)\\s+[\"':](\\w+)[\"']?(.*)$", Pattern.MULTILINE);
    private static final Pattern INDEX = Pattern.compile("^\\s*t\\.index\\s+(\\[[^\\]]*]|[\"':]\\w+[\"']?)(.*)$", Pattern.MULTILINE);
    private static final Pattern NAME = Pattern.compile("[\"':](\\w+)");
    private static final Pattern PRIMARY_KEY = Pattern.compile("primary_key:\\s*(?:\\[([^\\]]+)]|[\"':](\\w+))");
    private static final Pattern FOREIGN_KEY = Pattern.compile(
        "^\\s*add_foreign_key\\s+[\"':]([\\w.]+)[\"']?,\\s*[\"':]([\\w.]+)[\"']?(?:.*column:\\s*[\"':](\\w+))?", Pattern.MULTILINE);
    private static final Pattern CLASS = Pattern.compile("^\\s*class\\s+([\\w:]+)\\s*<\\s*([\\w:]+)", Pattern.MULTILINE);
    private static final Pattern TABLE_NAME = Pattern.compile("self\\.table_name\\s*=\\s*[\"']([\\w.]+)");
    private static final Pattern BELONGS_TO = Pattern.compile("^\\s*belongs_to\\s+:(\\w+)(.*)$", Pattern.MULTILINE);
    private static final Pattern CLASS_NAME = Pattern.compile("class_name:\\s*[\"':]+([\\w:]+)");
    private static final Pattern KEY_NAME = Pattern.compile("foreign_key:\\s*[\"':](\\w+)");
    private static final Set<String> NO_COLUMNS = Set.of("index", "foreign_key", "check_constraint", "unique_constraint");

    private record Association(String model, String field, String target) {
    }

    private final List<Association> associations = new ArrayList<>();
    private final Map<String, String> tablesOfModels = new HashMap<>();

    @Override
    public String getId() {
        return "rails-schema";
    }

    @Override
    public String getDisplayName() {
        return "Rails Schema Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.RUBY);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/db/schema.rb", "**/app/models/**/*.rb");
    }

    @Override
    protected String technology() {
        return "Ruby on Rails";
    }

    @Override
    public ScanResult scan(ScanContext context) {
        associations.clear();
        tablesOfModels.clear();
        return super.scan(context);
    }

    @Override
    protected boolean isRelevant(String content) {
        return content.contains("create_table") || content.contains("belongs_to") || content.contains("table_name");
    }

    @Override
    protected void read(String path, String content, Findings findings) {
        if (path.endsWith("schema.rb")) {
            TABLE.matcher(content).results().forEach(table -> readTable(table.group(1), table.group(2), table.group(3), findings));
            FOREIGN_KEY.matcher(content).results().forEach(key -> findings.reference(key.group(1),
                key.group(3) != null ? key.group(3) : singular(key.group(2)) + "_id", key.group(2)));
            return;
        }
        Matcher type = CLASS.matcher(content);
        if (!type.find()) {
            return;
        }
        Matcher name = TABLE_NAME.matcher(content);
        if (name.find()) {
            tablesOfModels.put(type.group(1), name.group(1));
        }
        BELONGS_TO.matcher(content).results().filter(association -> !association.group(2).contains("polymorphic"))
            .forEach(association -> {
                Matcher target = CLASS_NAME.matcher(association.group(2));
                Matcher key = KEY_NAME.matcher(association.group(2));
                associations.add(new Association(type.group(1), key.find() ? key.group(1) : association.group(1) + "_id",
                    target.find() ? target.group(1).replaceAll("^:+", "") : association.group(1)));
            });
    }

    private static void readTable(String table, String options, String body, Findings findings) {
        List<DataEntity.Field> fields = new ArrayList<>();
        String primaryKey = null;
        Matcher key = PRIMARY_KEY.matcher(options);
        if (key.find()) {
            primaryKey = key.group(1) != null ? key.group(1).replaceAll("[\"':]", "") : key.group(2);
        } else if (!options.contains("id: false")) {
            primaryKey = "id";
            fields.add(new DataEntity.Field("id", options.contains("id: :uuid") ? "uuid" : "bigint", false, null));
        }
        COLUMN.matcher(body).results().filter(column -> !NO_COLUMNS.contains(column.group(1))).forEach(column ->
            fields.add(new DataEntity.Field(column.group(2), column.group(1), !column.group(3).contains("null: false"), null)));
        INDEX.matcher(body).results().forEach(index -> findings.index(table, NAME.matcher(index.group(1)).results().map(name -> name.group(1)).toList(),
            index.group(2).contains("unique: true")));
        findings.table(table, table, "table", fields, primaryKey, "Rails table");
    }

    /** Most Rails projects have no foreign keys in the database. The models say what belongs together. */
    @Override
    protected void finish(Findings findings) {
        associations.forEach(association -> table(association.model(), findings).ifPresent(source ->
            table(association.target(), findings).ifPresent(target -> findings.reference(source, association.field(), target))));
    }

    private Optional<String> table(String model, Findings findings) {
        if (tablesOfModels.containsKey(model)) {
            return findings.tableOf(tablesOfModels.get(model));
        }
        String name = model.replaceAll("([a-z0-9])([A-Z])", "$1_$2").replaceAll("([A-Z]+)([A-Z][a-z])", "$1_$2").toLowerCase(Locale.ROOT);
        return Stream.of(name.replace("::", "_"), name.substring(name.lastIndexOf(':') + 1))
            .flatMap(singular -> findings.tableOf(plural(singular)).stream()).findFirst();
    }

    private static String plural(String word) {
        if (word.matches(".*[^aeiou]y")) {
            return word.substring(0, word.length() - 1) + "ies";
        }
        return word.matches(".*(s|x|z|ch|sh)") ? word + "es" : word + "s";
    }

    private static String singular(String word) {
        return word.endsWith("ies") ? word.substring(0, word.length() - 3) + "y" : word.replaceAll("s$", "");
    }
}
