package com.docarchitect.core.scanner.impl.python;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractSourceScanner;
import com.docarchitect.core.scanner.base.SourceText;
import com.docarchitect.core.util.Technologies;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds MongoDB collections that Python code uses with PyMongo or Motor. There is no schema, so the fields are those that the code writes or
 * searches.
 */
public class PyMongoScanner extends AbstractSourceScanner {

    private static final Pattern LIBRARY = Pattern.compile("(?m)^\\s*(?:from|import)\\s+(?:pymongo|motor|flask_pymongo)\\b");
    private static final String OPERATIONS = "(?:insert|update|delete|replace|count|bulk)_\\w+|find|find_one\\w*|aggregate|distinct|create_index(?:es)?|save|estimated_document_count";
    private static final String DATABASE = "(?:\\w+\\.)*\\w*(?:db|database|mongo)\\w*";
    private static final Pattern NAMED = Pattern.compile("(?i)\\b" + DATABASE + "(?:\\(\\))?(?:\\[\\s*[\"']([\\w.-]+)[\"']\\s*]|\\.get_collection\\(\\s*[\"']([\\w.-]+)[\"'])");
    private static final Pattern VARIABLE = Pattern.compile("(?i)\\b(\\w+)\\s*=\\s*(?:await\\s+)?" + DATABASE
        + "(?:\\[\\s*[\"']([\\w.-]+)[\"']\\s*]|\\.get_collection\\(\\s*[\"']([\\w.-]+)[\"'][^)]*\\)|\\.(\\w+))\\s*$", Pattern.MULTILINE);
    private static final Pattern USE = Pattern.compile("(?i)(?:\\b" + DATABASE + "(?:\\(\\))?\\.(\\w+)|\\b(?:self\\.)?(\\w+)|[\\[(]\\s*[\"']([\\w.-]+)[\"']\\s*[\\])])\\.(" + OPERATIONS + ")\\s*(\\()");
    private static final Pattern KEY = Pattern.compile("^[\"']([A-Za-z_][\\w]*)[\"']\\s*:\\s*(.*)$", Pattern.DOTALL);
    private static final Pattern DATABASE_NAME = Pattern.compile("(?i)\\bMongoClient\\(.*");

    private final Map<String, Map<String, DataEntity.Field>> collections = new TreeMap<>();
    private final Map<String, String> files = new HashMap<>();
    private boolean isUsed;

    @Override
    public String getId() {
        return "pymongo";
    }

    @Override
    public String getDisplayName() {
        return "PyMongo Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.PYTHON);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.py");
    }

    @Override
    protected String technology() {
        return "MongoDB";
    }

    @Override
    public ScanResult scan(ScanContext context) {
        collections.clear();
        files.clear();
        isUsed = false;
        return super.scan(context);
    }

    @Override
    protected boolean isRelevant(String content) {
        isUsed |= LIBRARY.matcher(content).find();
        return USE.matcher(content).find();
    }

    @Override
    protected void read(String path, String content, Findings findings) {
        if (path.matches("(?:.*/)?(?:tests?/.*|test_\\w+\\.py|conftest\\.py)")) {
            return;
        }
        Map<String, String> variables = new HashMap<>();
        String text = String.join("\n", PythonClasses.statements(content));
        text.lines().filter(line -> !DATABASE_NAME.matcher(line).find()).forEach(line -> {
            Matcher variable = VARIABLE.matcher(line);
            if (variable.find()) {
                variables.put(variable.group(1), variable.group(2) != null ? variable.group(2) : variable.group(3) != null ? variable.group(3) : variable.group(4));
            }
            NAMED.matcher(line).results().forEach(named -> collection(named.group(1) != null ? named.group(1) : named.group(2), path));
        });
        Matcher use = USE.matcher(text);
        while (use.find()) {
            String name = use.group(1) != null ? use.group(1) : use.group(3) != null ? use.group(3) : variables.get(use.group(2));
            if (name == null || use.group(1) != null && name.matches(OPERATIONS)) {
                continue;
            }
            Map<String, DataEntity.Field> fields = collection(name, path);
            List<String> arguments = SourceText.arguments(text, use.start(5));
            if (use.group(4).startsWith("create_index")) {
                List<String> columns = arguments.stream().findFirst().map(first -> Pattern.compile("[\"']([\\w.]+)[\"']").matcher(first).results()
                    .map(column -> column.group(1)).toList()).orElse(List.of());
                findings.index(name, columns, arguments.stream().anyMatch(argument -> argument.matches("unique\\s*=\\s*True")));
            } else if (!use.group(4).equals("aggregate")) {
                arguments.forEach(argument -> document(argument, fields, 0));
            }
        }
    }

    private Map<String, DataEntity.Field> collection(String name, String path) {
        files.putIfAbsent(name, path);
        return collections.computeIfAbsent(name, key -> new LinkedHashMap<>());
    }

    /** Reads the names in a dictionary. Names that start with "$" are operators with a document in them. */
    private static void document(String text, Map<String, DataEntity.Field> fields, int depth) {
        if (!text.startsWith("{") || depth > 2) {
            return;
        }
        for (String part : SourceText.arguments(text, 0)) {
            Matcher entry = KEY.matcher(part);
            if (entry.matches()) {
                String value = entry.group(2).strip();
                fields.putIfAbsent(entry.group(1), new DataEntity.Field(entry.group(1), type(value), true, null));
            } else if (part.matches("(?s)[\"']\\$(?:set|setOnInsert|inc|push|addToSet|unset)[\"']\\s*:.*")) {
                document(part.substring(part.indexOf(':') + 1).strip(), fields, depth + 1);
            }
        }
    }

    private static String type(String value) {
        return value.matches("[\"'].*") ? "string" : value.matches("-?\\d+") ? "int" : value.matches("-?\\d+\\.\\d+") ? "double"
            : value.matches("True|False") ? "bool" : value.startsWith("[") ? "array" : value.contains("datetime") ? "date"
            : value.startsWith("ObjectId") ? "ObjectId" : "unknown";
    }

    @Override
    protected void finish(Findings findings) {
        if (!isUsed) {
            return;
        }
        collections.forEach((name, fields) -> {
            fields.putIfAbsent("_id", new DataEntity.Field("_id", "ObjectId", false, null));
            findings.in(files.get(name));
            findings.table(name, name, "collection", List.copyOf(fields.values()), "_id", "MongoDB collection, with the fields that the code uses");
        });
    }
}
