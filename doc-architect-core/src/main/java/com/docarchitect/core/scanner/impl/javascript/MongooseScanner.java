package com.docarchitect.core.scanner.impl.javascript;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractSourceScanner;
import com.docarchitect.core.scanner.base.SourceText;
import com.docarchitect.core.scanner.base.TableNames;
import com.docarchitect.core.util.Technologies;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds MongoDB collections in schemas of Mongoose, with the documents inside them, references and indexes.
 *
 * <p>Only schemas with a model are collections. The others are parts of documents. Classes with {@code @Schema} are read by
 * {@link TypeScriptEntityScanner}.</p>
 */
public class MongooseScanner extends AbstractSourceScanner {

    private static final int MAX_DEPTH = 5;
    private static final Pattern SCHEMA = Pattern.compile("(?:(?:const|let|var)\\s+(\\w+)\\s*(?::[^=;]+)?=\\s*)?new\\s+(?:\\w+\\.)?Schema\\s*(?:<[^(;]*>)?\\s*(\\()");
    private static final Pattern MODEL = Pattern.compile("\\bmodel\\s*(?:<[^(;]*>)?\\s*(\\()\\s*[\"'`]");
    private static final Pattern FEATURE = Pattern.compile("\\bname:\\s*(?:[\"'`](\\w+)[\"'`]|(\\w+)\\.name)\\s*,\\s*schema:\\s*(\\w+)");
    private static final Pattern INDEX = Pattern.compile("\\b(\\w+)\\.index\\s*(\\()");
    private static final Pattern OBJECT_ID = Pattern.compile("(?:\\w+\\.)*ObjectId");
    private static final Pattern VARIABLE = Pattern.compile("\\w+");
    private static final String ID = "_id";

    private record Schema(String path, String definition, Map<String, String> options) {
    }

    private record Model(String path, String name, String schema, String collection) {
    }

    private record Index(String path, String schema, List<String> arguments) {
    }

    private final Map<String, List<Schema>> schemas = new HashMap<>();
    private final List<Model> models = new ArrayList<>();
    private final List<Index> indexes = new ArrayList<>();

    @Override
    public String getId() {
        return "mongoose";
    }

    @Override
    public String getDisplayName() {
        return "Mongoose Scanner";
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
        return "MongoDB";
    }

    @Override
    public ScanResult scan(ScanContext context) {
        schemas.clear();
        models.clear();
        indexes.clear();
        return super.scan(context);
    }

    @Override
    protected boolean isRelevant(String content) {
        return content.contains("mongoose");
    }

    @Override
    protected void read(String path, String content, Findings findings) {
        String text = SourceText.withoutComments(content);
        Matcher schema = SCHEMA.matcher(text);
        while (schema.find()) {
            List<String> arguments = SourceText.arguments(text, schema.start(2));
            if (!arguments.isEmpty()) {
                // A schema without a variable is used where it is
                String name = schema.group(1) != null ? schema.group(1) : "@" + schema.start();
                schemas.computeIfAbsent(name, key -> new ArrayList<>()).add(new Schema(path, arguments.getFirst(),
                    arguments.size() > 1 ? JavaScriptObject.read(arguments.get(1)) : Map.of()));
            }
        }
        MODEL.matcher(text).results().forEach(model -> {
            List<String> arguments = SourceText.arguments(text, model.start(1));
            if (arguments.size() > 1) {
                models.add(new Model(path, SourceText.literal(arguments.getFirst()).orElse(""), arguments.get(1),
                    arguments.size() > 2 ? SourceText.literal(arguments.get(2)).orElse(null) : null));
            }
        });
        FEATURE.matcher(text).results().forEach(model ->
            models.add(new Model(path, model.group(1) != null ? model.group(1) : model.group(2), model.group(3), null)));
        INDEX.matcher(text).results().forEach(index ->
            indexes.add(new Index(path, index.group(1), SourceText.arguments(text, index.start(2)))));
    }

    @Override
    protected void finish(Findings findings) {
        for (Model model : models) {
            Schema schema = schema(model.schema(), model.path());
            if (schema == null || model.name().isEmpty()) {
                continue;
            }
            String collection = model.collection() != null ? model.collection()
                : JavaScriptObject.text(schema.options(), "collection").orElseGet(() -> TableNames.plural(model.name().toLowerCase(Locale.ROOT)));
            Map<String, DataEntity.Field> fields = new LinkedHashMap<>();
            fields.put(ID, new DataEntity.Field(ID, "ObjectId", false, null));
            fields(schema, schema.definition(), collection, "", findings, 0).forEach(field -> fields.put(field.name(), field));
            if (schema.options().containsKey("timestamps") && !"false".equals(schema.options().get("timestamps"))) {
                List.of("createdAt", "updatedAt").forEach(name -> fields.putIfAbsent(name, new DataEntity.Field(name, "Date", false, null)));
            }
            indexes.stream().filter(index -> index.schema().equals(model.schema()) && index.path().equals(schema.path())).forEach(index ->
                findings.index(collection, List.copyOf(JavaScriptObject.read(index.arguments().isEmpty() ? "" : index.arguments().getFirst()).keySet()),
                    index.arguments().size() > 1 && "true".equals(JavaScriptObject.read(index.arguments().get(1)).get("unique"))));
            findings.in(schema.path());
            findings.table(collection, model.name(), "collection", List.copyOf(fields.values()), ID, "Mongoose model: " + model.name());
        }
    }

    /** Returns the schema with a variable name, in the nearest file, or a new one as it is written. */
    private Schema schema(String expression, String path) {
        Matcher written = SCHEMA.matcher(expression);
        if (written.lookingAt()) {
            List<String> arguments = SourceText.arguments(expression, written.start(2));
            return arguments.isEmpty() ? null : new Schema(path, arguments.getFirst(),
                arguments.size() > 1 ? JavaScriptObject.read(arguments.get(1)) : Map.of());
        }
        String name = expression.substring(expression.lastIndexOf('.') + 1).strip();
        List<Schema> same = schemas.getOrDefault(name, List.of());
        return same.stream().filter(schema -> schema.path().equals(path)).findFirst().or(() -> same.stream().findFirst()).orElse(null);
    }

    private List<DataEntity.Field> fields(Schema schema, String definition, String collection, String prefix, Findings findings, int depth) {
        List<DataEntity.Field> fields = new ArrayList<>();
        if (depth < MAX_DEPTH) {
            JavaScriptObject.read(definition).forEach((name, value) -> fields.add(field(schema, name, value, collection, prefix + name, findings, depth)));
        }
        return fields;
    }

    private DataEntity.Field field(Schema schema, String name, String value, String collection, String path, Findings findings, int depth) {
        Map<String, String> options = JavaScriptObject.read(value);
        // "type" can also be a field of the document: {type: {type: String}}
        boolean hasType = options.containsKey("type") && !options.get("type").startsWith("{ type") && !options.get("type").startsWith("{type");
        String type = hasType ? options.get("type") : value;
        boolean isRequired = hasType && options.getOrDefault("required", "false").matches("(?s)true|\\[\\s*true.*");
        boolean isList = type.startsWith("[");
        if (isList) {
            List<String> items = JavaScriptObject.list(type);
            String item = items.isEmpty() ? "Mixed" : items.getFirst();
            Map<String, String> itemOptions = JavaScriptObject.read(item);
            if (itemOptions.containsKey("type") && !itemOptions.get("type").startsWith("{")) {
                options = itemOptions;
                item = itemOptions.get("type");
                hasType = true;
            }
            type = item;
        }
        String suffix = isList ? "[]" : "";
        if (hasType && options.getOrDefault("unique", "false").startsWith("true")) {
            findings.index(collection, List.of(path), true);
        } else if (hasType && !options.getOrDefault("index", "false").equals("false")) {
            findings.index(collection, List.of(path), false);
        }
        List<DataEntity.Field> inner = List.of();
        if (type.startsWith("{")) {
            inner = fields(schema, type, collection, path + ".", findings, depth + 1);
            type = "Object";
        } else if (OBJECT_ID.matcher(type).matches()) {
            String target = options.getOrDefault("ref", "").replaceAll("[\"'`]|\\.\\w+$", "");
            if (!target.isEmpty()) {
                findings.reference(collection, path, target);
            }
            type = "ObjectId";
        } else {
            Schema other = type.startsWith("new ") || VARIABLE.matcher(type).matches() && schemas.containsKey(type) ? schema(type, schema.path()) : null;
            if (other != null) {
                inner = fields(other, other.definition(), collection, path + ".", findings, depth + 1);
                type = type.startsWith("new ") ? "Object" : type;
            } else {
                type = type.substring(type.lastIndexOf('.') + 1);
            }
        }
        return new DataEntity.Field(name, type + suffix, !isRequired, null, inner);
    }
}
