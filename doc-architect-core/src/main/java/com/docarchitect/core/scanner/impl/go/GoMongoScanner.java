package com.docarchitect.core.scanner.impl.go;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractSourceScanner;
import com.docarchitect.core.scanner.base.SourceText;
import com.docarchitect.core.util.Technologies;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the MongoDB collections that Go code uses, with the official driver or with mgo, such as
 * {@code db.Collection("orders")} and {@code session.DB("").C("orders")}.
 *
 * <p>Go code doesn't say which struct a collection holds. The fields come from the struct with the same name,
 * or else from the struct that the functions using the collection mention most. A field with the id of another
 * document is a reference when it has the name of a collection, such as {@code customer_id} or {@code addresses}.</p>
 */
public class GoMongoScanner extends AbstractSourceScanner {

    private static final Pattern DRIVER = Pattern.compile("\"(?:gopkg\\.in/mgo\\.v2|github\\.com/globalsign/mgo|go\\.mongodb\\.org/mongo-driver/(?:v2/)?mongo)\"");
    private static final Pattern COLLECTION = Pattern.compile("\\.(?:Collection|C)\\(\\s*(?:\"([\\w.-]+)\"|(\\w+))\\s*[,)]");
    private static final Pattern CONSTANT = Pattern.compile("(?m)^\\s*(?:const\\s+|var\\s+)?(\\w+)\\s*(?:string\\s*)?=\\s*\"([\\w.-]+)\"\\s*$");
    private static final Pattern FUNCTION = Pattern.compile("(?m)^func\\b.*(\\{)[ \\t]*$");
    private static final Pattern STRUCT = Pattern.compile("(?m)^\\s*(?:type\\s+)?(\\w+)\\s+struct\\s*(\\{)");
    private static final Pattern FIELD = Pattern.compile("(?m)^\\s*\\*?([\\w.]+)(?:[ \\t]+([^`\\n]+?))?[ \\t]*(?:`([^`\\n]*)`)?[ \\t]*$");
    private static final Pattern TAG = Pattern.compile("\\bbson:\"([^\",]*)([^\"]*)\"");
    private static final Pattern OBJECT_ID = Pattern.compile("(?i).*\\bobjectid\\b.*");
    private static final Pattern WORD = Pattern.compile("\\w+");
    private static final String ID = "_id";

    /** A struct that can be stored. Embedded structs are kept by name, because they can be in another package. */
    private record Document(String path, String name, List<DataEntity.Field> fields, List<String> embedded) {
    }

    /** A collection, with how often the functions that use it mention each name. */
    private record Use(String path, Map<String, Integer> mentions) {
    }

    private final Map<String, List<Document>> documents = new HashMap<>();
    private final Map<String, Use> uses = new TreeMap<>();

    @Override
    public String getId() {
        return "go-mongodb";
    }

    @Override
    public String getDisplayName() {
        return "Go MongoDB Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.GO, Technologies.GOLANG);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.go");
    }

    @Override
    protected String technology() {
        return "MongoDB";
    }

    @Override
    public ScanResult scan(ScanContext context) {
        documents.clear();
        uses.clear();
        return super.scan(context);
    }

    @Override
    protected boolean isRelevant(String content) {
        return content.contains("bson:\"") || DRIVER.matcher(content).find();
    }

    @Override
    protected void read(String path, String content, Findings findings) {
        if (path.endsWith("_test.go") || GoFiles.isForTests(path)) {
            return;
        }
        String code = SourceText.withoutComments(content);
        readDocuments(path, code);
        if (DRIVER.matcher(content).find()) {
            readCollections(path, code);
        }
    }

    private void readDocuments(String path, String code) {
        Matcher struct = STRUCT.matcher(code);
        while (struct.find()) {
            int close = SourceText.closing(code, struct.start(2));
            String body = close < 0 ? "" : code.substring(struct.end(), close);
            if (!body.contains("bson:\"")) {
                continue;
            }
            List<DataEntity.Field> fields = new ArrayList<>();
            List<String> embedded = new ArrayList<>();
            Matcher field = FIELD.matcher(body);
            while (field.find()) {
                Matcher tag = TAG.matcher(field.group(3) == null ? "" : field.group(3));
                boolean tagged = tag.find();
                String type = field.group(2);
                if (tagged && tag.group(2).contains("inline")) {
                    embedded.add(simpleName(type == null ? field.group(1) : type));
                } else if (type != null && (tagged ? !"-".equals(tag.group(1)) : Character.isUpperCase(field.group(1).charAt(0)))) {
                    String name = tagged && !tag.group(1).isEmpty() ? tag.group(1) : field.group(1).toLowerCase(Locale.ROOT);
                    fields.add(new DataEntity.Field(name, type, type.startsWith("*") || tagged && tag.group(2).contains("omitempty"), null));
                }
            }
            documents.computeIfAbsent(struct.group(1), name -> new ArrayList<>()).add(new Document(path, struct.group(1), fields, embedded));
        }
    }

    private void readCollections(String path, String code) {
        Map<String, String> constants = new HashMap<>();
        CONSTANT.matcher(code).results().forEach(constant -> constants.put(constant.group(1), constant.group(2)));
        addUses(path, code, constants, "");
        Matcher function = FUNCTION.matcher(code);
        while (function.find()) {
            int close = SourceText.closing(code, function.start(1));
            if (close > 0) {
                addUses(path, code.substring(function.start(), close), constants, code.substring(function.start(), close));
            }
        }
    }

    private void addUses(String path, String code, Map<String, String> constants, String mentioned) {
        COLLECTION.matcher(code).results().map(use -> use.group(1) != null ? use.group(1) : constants.get(use.group(2)))
            .filter(name -> name != null).distinct().forEach(name -> {
                Map<String, Integer> mentions = uses.computeIfAbsent(name, key -> new Use(path, new HashMap<>())).mentions();
                WORD.matcher(mentioned).results().forEach(word -> mentions.merge(word.group(), 1, Integer::sum));
            });
    }

    @Override
    protected void finish(Findings findings) {
        uses.forEach((collection, use) -> {
            Map<String, DataEntity.Field> fields = new LinkedHashMap<>();
            documentOf(collection, use).ifPresent(document -> addFields(document, fields, 0));
            findings.table(collection, collection, "collection", List.copyOf(fields.values()), fields.containsKey(ID) ? ID : null,
                "MongoDB collection in " + use.path());
            fields.values().stream().filter(field -> !ID.equals(field.name()) && OBJECT_ID.matcher(field.dataType()).matches())
                .forEach(field -> uses.keySet().stream().filter(target -> isSame(field.name().replaceFirst("(?i)_?ids?$", ""), target))
                    .findFirst().ifPresent(target -> findings.reference(collection, field.name(), target)));
        });
    }

    private Optional<Document> documentOf(String collection, Use use) {
        List<Document> candidates = documents.values().stream().map(same -> closest(same, use.path())).toList();
        Comparator<Document> best = Comparator.<Document>comparingInt(document -> use.mentions().getOrDefault(document.name(), 0))
            .thenComparing(Document::name, Comparator.reverseOrder());
        // "MongoCard" is the stored form of "Card", so the name only has to end with the name of the collection
        return candidates.stream().filter(document -> endsWith(document.name(), collection)).max(best)
            .or(() -> candidates.stream().filter(document -> use.mentions().containsKey(document.name()))
                .filter(document -> uses.keySet().stream().noneMatch(other -> endsWith(document.name(), other))).max(best));
    }

    private void addFields(Document document, Map<String, DataEntity.Field> fields, int depth) {
        document.fields().forEach(field -> fields.put(field.name(), field));
        if (depth < 3) {
            document.embedded().stream().map(documents::get).filter(same -> same != null)
                .forEach(same -> {
                    Map<String, DataEntity.Field> inner = new LinkedHashMap<>();
                    addFields(closest(same, document.path()), inner, depth + 1);
                    inner.forEach(fields::putIfAbsent);
                });
        }
    }

    /** Returns the struct in the nearest directory, because services can have structs with the same name. */
    private static Document closest(List<Document> same, String path) {
        return same.stream().max(Comparator.comparingInt(document -> commonStart(document.path(), path))).orElseThrow();
    }

    private static int commonStart(String one, String other) {
        int length = 0;
        while (length < Math.min(one.length(), other.length()) && one.charAt(length) == other.charAt(length)) {
            length++;
        }
        return length;
    }

    private static boolean endsWith(String struct, String collection) {
        String name = plain(struct);
        return singulars(collection).stream().anyMatch(singular -> name.endsWith(singular));
    }

    private static boolean isSame(String field, String collection) {
        String name = plain(field);
        return name.equals(plain(collection)) || singulars(collection).contains(name);
    }

    private static List<String> singulars(String collection) {
        String name = plain(collection);
        return name.endsWith("ies") ? List.of(name.substring(0, name.length() - 3) + "y")
            : name.endsWith("sses") || name.endsWith("xes") || name.endsWith("ches") ? List.of(name.substring(0, name.length() - 2))
            : name.endsWith("s") ? List.of(name.substring(0, name.length() - 1)) : List.of(name);
    }

    private static String plain(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private static String simpleName(String type) {
        return type.substring(type.lastIndexOf('.') + 1).replace("*", "");
    }
}
