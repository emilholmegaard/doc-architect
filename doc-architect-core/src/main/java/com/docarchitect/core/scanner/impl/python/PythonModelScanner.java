package com.docarchitect.core.scanner.impl.python;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractSourceScanner;
import com.docarchitect.core.scanner.base.SourceText;
import com.docarchitect.core.scanner.base.TableNames;
import com.docarchitect.core.scanner.impl.python.PythonClasses.Assignment;
import com.docarchitect.core.scanner.impl.python.PythonClasses.PythonClass;
import com.docarchitect.core.util.Technologies;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds tables of Peewee and Tortoise ORM, and collections of MongoEngine and Beanie, in Python classes.
 *
 * <p>All four describe a field by a class, and differ in names. Documents inside other documents are fields with fields of their own.</p>
 */
public class PythonModelScanner extends AbstractSourceScanner {

    private static final int MAX_DEPTH = 5;
    private static final Pattern LIBRARY = Pattern.compile("(?m)^\\s*(?:from|import)\\s+(peewee|playhouse|tortoise|mongoengine|flask_mongoengine|beanie|odmantic)\\b");
    private static final Pattern FIELD = Pattern.compile("^(?:\\w+\\.)*(\\w+Field\\w*|\\w*Link)\\s*(\\()", Pattern.DOTALL);
    private static final Pattern REFERENCE = Pattern.compile("(?:ForeignKey|OneToOne|ManyToMany|Reference|GenericLazyReference|LazyReference|CachedReference)Field|DeferredForeignKey");
    private static final Pattern LINK = Pattern.compile("\\b(?:Link|Reference)\\s*[\\[(]\\s*[\"']?(\\w+)");
    private static final Pattern WRAPPER = Pattern.compile("(?i)^(?:typing\\.)?(?:Optional|List|Set|Annotated|Indexed|Dict\\[\\s*\\w+\\s*,|Sequence)\\s*[\\[(]?\\s*");
    private static final Pattern NAME = Pattern.compile("[\"'](\\w+)[\"']");
    private static final Set<String> DOCUMENTS = Set.of("Document", "DynamicDocument");
    private static final Set<String> TABLES = Set.of("Model");

    private record Source(String path, String library, PythonClass type) {
    }

    private final Map<String, Source> classes = new LinkedHashMap<>();

    @Override
    public String getId() {
        return "python-models";
    }

    @Override
    public String getDisplayName() {
        return "Python Model Scanner";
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
        return "Python";
    }

    @Override
    public ScanResult scan(ScanContext context) {
        classes.clear();
        return super.scan(context);
    }

    @Override
    protected boolean isRelevant(String content) {
        // Parts of documents are often plain Pydantic classes in files of their own
        return LIBRARY.matcher(content).find() || content.contains("BaseModel") || content.contains("EmbeddedDocument");
    }

    @Override
    protected void read(String path, String content, Findings findings) {
        Matcher library = LIBRARY.matcher(content);
        String name = library.find() ? library.group(1).replace("playhouse", "peewee").replace("flask_", "") : "";
        PythonClasses.read(content).forEach(type -> classes.merge(type.name(), new Source(path, name, type),
            (first, second) -> first.library().isEmpty() && !second.library().isEmpty() ? second : first));
    }

    @Override
    protected void finish(Findings findings) {
        for (Source source : classes.values()) {
            String library = library(source, new HashSet<>());
            if (library == null || "True".equals(option(source.type(), "abstract").orElse("")) || isBase(source)) {
                continue;
            }
            boolean isDocument = !library.equals("peewee") && !library.equals("tortoise");
            String name = table(source.type(), library);
            findings.in(source.path());
            Map<String, DataEntity.Field> fields = new LinkedHashMap<>();
            List<String> primaryKey = new ArrayList<>();
            fields(source, name, "", findings, primaryKey, 0).forEach(field -> fields.put(field.name(), field));
            if (primaryKey.isEmpty()) {
                primaryKey.add(isDocument ? "_id" : "id");
                fields.putIfAbsent(primaryKey.getFirst(), new DataEntity.Field(primaryKey.getFirst(), isDocument ? "ObjectId" : "INTEGER", false, null));
            }
            indexes(source.type(), name, findings);
            findings.table(name, source.type().name(), isDocument ? "collection" : "table", List.copyOf(fields.values()),
                String.join(", ", primaryKey), library + " model: " + source.type().name());
        }
    }

    /** Returns the library that the class stores its data with, also through a base class of the project. */
    private String library(Source source, Set<String> seen) {
        if (!seen.add(source.type().name())) {
            return null;
        }
        for (String base : source.type().bases()) {
            String name = base.substring(base.lastIndexOf('.') + 1);
            boolean isTable = Set.of("peewee", "tortoise").contains(source.library()) && TABLES.contains(name);
            boolean isDocument = !isTable && !source.library().isEmpty() && !Set.of("peewee", "tortoise").contains(source.library())
                && (DOCUMENTS.contains(name) || source.library().equals("odmantic") && name.equals("Model"));
            if (isTable || isDocument) {
                return source.library();
            }
            String inherited = classes.containsKey(name) ? library(classes.get(name), seen) : null;
            if (inherited != null) {
                return inherited;
            }
        }
        return null;
    }

    /** A class without fields of its own that others extend only has settings, such as the database. */
    private boolean isBase(Source source) {
        return source.type().assignments().stream().noneMatch(assignment -> FIELD.matcher(assignment.value()).find()) && source.type().annotated().isEmpty()
            && classes.values().stream().anyMatch(other -> other.type().bases().contains(source.type().name()));
    }

    private static String table(PythonClass type, String library) {
        return option(type, "table_name").or(() -> option(type, "db_table")).or(() -> option(type, "table")).or(() -> option(type, "name"))
            .or(() -> option(type, "collection")).flatMap(SourceText::literal).orElseGet(() -> switch (library) {
                case "mongoengine" -> TableNames.snake(type.name());
                case "beanie" -> type.name();
                case "odmantic" -> TableNames.snake(type.name());
                default -> type.name().toLowerCase(Locale.ROOT);
            });
    }

    /** Options are in a class inside the model, or in a dictionary with the name "meta". */
    private static Optional<String> option(PythonClass type, String name) {
        return type.inner().stream().filter(inner -> Set.of("Meta", "Settings", "Collection").contains(inner.name())).flatMap(inner -> inner.assignments().stream())
            .filter(assignment -> assignment.name().equals(name)).map(Assignment::value).findFirst()
            .or(() -> type.assignments().stream().filter(assignment -> assignment.name().equals("meta") && assignment.value().startsWith("{"))
                .flatMap(assignment -> SourceText.arguments(assignment.value(), 0).stream())
                .filter(entry -> entry.matches("(?s)[\"']" + name + "[\"']\\s*:.*")).map(entry -> entry.substring(entry.indexOf(':') + 1).strip()).findFirst());
    }

    private static void indexes(PythonClass type, String table, Findings findings) {
        option(type, "indexes").filter(list -> list.startsWith("[") || list.startsWith("(")).ifPresent(list -> SourceText.arguments(list, 0).forEach(index -> {
            boolean isUnique = index.matches("(?s).*\\bunique[\"']?\\s*[:=]\\s*True.*") || index.matches("(?s)\\(\\s*\\(.*,\\s*True\\s*\\)");
            List<String> names = NAME.matcher(index).results().map(name -> name.group(1)).filter(name -> !Set.of("fields", "unique", "name", "sparse").contains(name)).toList();
            findings.index(table, names, isUnique);
        }));
    }

    private List<DataEntity.Field> fields(Source source, String table, String prefix, Findings findings, List<String> primaryKey, int depth) {
        List<DataEntity.Field> fields = new ArrayList<>();
        if (depth > MAX_DEPTH) {
            return fields;
        }
        source.type().bases().stream().map(base -> classes.get(base.substring(base.lastIndexOf('.') + 1))).filter(base -> base != null && base != source)
            .forEach(base -> fields.addAll(fields(base, table, prefix, findings, primaryKey, depth + 1)));
        for (Assignment assignment : source.type().assignments()) {
            Matcher field = FIELD.matcher(assignment.value());
            if (field.find()) {
                fields.add(field(assignment, field.group(1), SourceText.arguments(assignment.value(), field.start(2)), table, prefix, findings, primaryKey, depth));
            }
        }
        for (PythonClasses.Annotated field : source.type().annotated()) {
            if (!field.type().startsWith("ClassVar") && !FIELD.matcher(field.value()).find()) {
                fields.add(field(field, table, prefix, findings, primaryKey, depth));
            }
        }
        return fields;
    }

    private DataEntity.Field field(Assignment assignment, String kind, List<String> arguments, String table, String prefix, Findings findings, List<String> primaryKey, int depth) {
        String name = assignment.name();
        String all = String.join(",", arguments);
        String inner = arguments.stream().findFirst().orElse("");
        boolean isList = kind.contains("List");
        Matcher item = FIELD.matcher(inner);
        List<String> details = arguments;
        String type = kind;
        if (isList && item.find()) {
            type = item.group(1);
            details = SourceText.arguments(inner, item.start(2));
        }
        List<DataEntity.Field> fields = List.of();
        String target = details.stream().findFirst().map(text -> SourceText.literal(text).orElse(text)).map(text -> text.substring(text.lastIndexOf('.') + 1)).orElse("");
        if (type.startsWith("EmbeddedDocument") && classes.containsKey(target)) {
            fields = fields(classes.get(target), table, prefix + name + ".", findings, new ArrayList<>(), depth + 1);
            type = target;
        } else if (REFERENCE.matcher(type).matches()) {
            // Tables have the key in a column, documents keep the name
            name = type.startsWith("ForeignKey") || type.startsWith("OneToOne") || type.startsWith("Deferred") ? name + "_id" : name;
            findings.reference(table, prefix + name, target);
        }
        if (all.matches("(?s).*\\b(?:pk|primary_key)\\s*=\\s*True.*") || type.equals("AutoField") || type.equals("BigAutoField")) {
            primaryKey.add(name);
        }
        if (all.matches("(?s).*\\bunique\\s*=\\s*True.*")) {
            findings.index(table, List.of(prefix + name), true);
        } else if (all.matches("(?s).*\\b(?:db_)?index\\s*=\\s*True.*")) {
            findings.index(table, List.of(prefix + name), false);
        }
        boolean isNullable = all.matches("(?s).*\\bnull\\s*=\\s*True.*") || prefix.isEmpty() && !all.contains("required") && kind.equals("StringField");
        return new DataEntity.Field(name, type.replaceAll("Field$", "") + (isList || kind.startsWith("ManyToMany") ? "[]" : ""), isNullable, null, fields);
    }

    private DataEntity.Field field(PythonClasses.Annotated field, String table, String prefix, Findings findings, List<String> primaryKey, int depth) {
        String type = field.type();
        boolean isNullable = type.startsWith("Optional") || type.matches("(?s).*\\|\\s*None\\b.*");
        Matcher link = LINK.matcher(type);
        if (link.find()) {
            findings.reference(table, prefix + field.name(), link.group(1));
        } else if (field.value().matches("(?s)(?:\\w+\\.)?Reference\\s*\\(.*")) {
            findings.reference(table, prefix + field.name(), type);
        }
        if (type.startsWith("Indexed") || field.value().matches("(?s).*\\b(?:unique|index)\\s*=\\s*True.*")) {
            findings.index(table, List.of(prefix + field.name()), (type + field.value()).matches("(?s).*\\bunique\\s*=\\s*True.*"));
        }
        if (field.value().contains("primary_field=True")) {
            primaryKey.add(field.name());
        }
        String plain = type;
        while (WRAPPER.matcher(plain).lookingAt()) {
            plain = WRAPPER.matcher(plain).replaceFirst("");
        }
        Matcher word = Pattern.compile("\\w+").matcher(plain);
        Source inner = word.lookingAt() ? classes.get(word.group()) : null;
        List<DataEntity.Field> fields = inner == null || library(inner, new HashSet<>()) != null ? List.of()
            : fields(inner, table, prefix + field.name() + ".", findings, new ArrayList<>(), depth + 1);
        return new DataEntity.Field(field.name(), type.replaceAll("\\s+", " "), isNullable, null, fields);
    }
}
