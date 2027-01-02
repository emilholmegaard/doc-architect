package com.docarchitect.core.scanner.impl.dotnet;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractSourceScanner;
import com.docarchitect.core.scanner.base.SourceText;
import com.docarchitect.core.scanner.base.TableNames;
import com.docarchitect.core.util.Technologies;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds MongoDB collections in C# code that uses MongoDB.Driver, with the classes that are stored in them.
 */
public class MongoCollectionScanner extends AbstractSourceScanner {

    private static final int MAX_DEPTH = 5;
    private static final Pattern COLLECTION = Pattern.compile("\\bGetCollection<\\s*(?:\\w+\\.)*(\\w+)\\s*>\\s*(\\()");
    private static final Pattern TYPE = Pattern.compile("\\b(?:class|record)\\s+(\\w+)(?:<[^>{]*>)?\\s*(\\()?");
    private static final Pattern PROPERTY = Pattern.compile("((?:\\[[^\\[\\]]*(?:\\[[^\\]]*][^\\[\\]]*)*]\\s*)*)public\\s+(?:(?:virtual|required|override|new|readonly)\\s+)*([\\w.]+(?:<[^;{}=()]+>)?(?:\\[\\])?\\??)\\s+(\\w+)\\s*(?:\\{\\s*(?:\\[[^\\]]*]\\s*)?get\\b|;)");
    private static final Pattern ELEMENT = Pattern.compile("BsonElement\\(\\s*\"([^\"]+)\"");
    private static final Pattern WRAPPED = Pattern.compile("^(?:\\w+\\.)*(?:I?List|IEnumerable|ICollection|IReadOnly\\w+|HashSet|ISet|Nullable|Collection|(?:I)?Dictionary<\\s*[\\w.]+\\s*,|\\w+)\\s*<?\\s*([\\w.]+)");
    private static final Pattern CONSTANT = Pattern.compile("\\b(?:const|static\\s+readonly)\\s+string\\s+(\\w+)\\s*=\\s*\"([^\"]+)\"");
    private static final String ID = "_id";

    private record Document(String path, List<String> bases, String body) {
    }

    private record Use(String path, String type, String argument) {
    }

    private final Map<String, Document> documents = new HashMap<>();
    private final Map<String, String> constants = new HashMap<>();
    private final List<Use> uses = new ArrayList<>();

    @Override
    public String getId() {
        return "dotnet-mongodb";
    }

    @Override
    public String getDisplayName() {
        return "C# MongoDB Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.CSHARP, Technologies.DOTNET);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.cs");
    }

    @Override
    protected String technology() {
        return "MongoDB";
    }

    @Override
    public ScanResult scan(ScanContext context) {
        documents.clear();
        constants.clear();
        uses.clear();
        return super.scan(context);
    }

    @Override
    protected boolean isRelevant(String content) {
        return content.contains("class ") || content.contains("record ");
    }

    @Override
    protected void read(String path, String content, Findings findings) {
        if (content.contains("GetCollection<")) {
            String text = SourceText.withoutComments(content);
            COLLECTION.matcher(text).results().forEach(use -> uses.add(new Use(path, use.group(1),
                SourceText.arguments(text, use.start(2)).stream().findFirst().orElse(""))));
        }
        if (content.contains("const string") || content.contains("static readonly string")) {
            CONSTANT.matcher(content).results().forEach(constant -> constants.putIfAbsent(constant.group(1), constant.group(2)));
        }
        Matcher type = TYPE.matcher(content);
        while (type.find()) {
            int open = content.indexOf('{', type.end());
            int semicolon = content.indexOf(';', type.end());
            if (open < 0 || semicolon >= 0 && semicolon < open) {
                continue;
            }
            String head = content.substring(type.end(), open);
            documents.putIfAbsent(type.group(1), new Document(path, head.contains(":") ? List.of(head.substring(head.indexOf(':') + 1).split(",")) : List.of(),
                content.substring(open, Math.max(open, SourceText.closing(content, open)))));
        }
    }

    @Override
    protected void finish(Findings findings) {
        Map<String, Use> collections = new TreeMap<>();
        for (Use use : uses) {
            // Code for all types, such as GetCollection<T>(name), doesn't say which ones there are
            if (documents.containsKey(use.type())) {
                collections.putIfAbsent(SourceText.literal(use.argument()).orElseGet(() -> constants.getOrDefault(
                    use.argument().substring(use.argument().lastIndexOf('.') + 1), TableNames.plural(use.type()))), use);
            }
        }
        collections.forEach((name, use) -> {
            Document document = documents.get(use.type());
            findings.in(document.path());
            findings.table(name, use.type(), "collection", fields(use.type(), 0), ID, "MongoDB document: " + use.type());
        });
        // Documents refer to each other by an id, and only its name says to which one
        collections.forEach((name, use) -> fields(use.type(), 0).stream().filter(field -> !field.name().equals(ID))
            .forEach(field -> collections.entrySet().stream().filter(other -> !other.getKey().equals(name))
                .filter(other -> field.name().replace("_", "").equalsIgnoreCase(other.getValue().type() + "id"))
                .findFirst().ifPresent(other -> findings.reference(name, field.name(), other.getKey()))));
    }

    private List<DataEntity.Field> fields(String type, int depth) {
        Document document = documents.get(type);
        List<DataEntity.Field> fields = new ArrayList<>();
        if (document == null || depth > MAX_DEPTH) {
            return fields;
        }
        document.bases().forEach(base -> fields.addAll(fields(base.strip().replaceAll("<.*", "").replaceAll(".*\\.", ""), depth + 1)));
        PROPERTY.matcher(SourceText.withoutComments(document.body())).results().filter(property -> !property.group(1).contains("BsonIgnore]")).forEach(property -> {
            Matcher element = ELEMENT.matcher(property.group(1));
            String dataType = property.group(2);
            boolean isId = property.group(1).contains("BsonId") || property.group(3).equalsIgnoreCase("id");
            Matcher wrapped = WRAPPED.matcher(dataType);
            String inner = dataType.contains("<") && wrapped.find() ? wrapped.group(1) : dataType.replaceAll("[?\\[\\]]", "");
            fields.add(new DataEntity.Field(isId && depth == 0 ? ID : element.find() ? element.group(1) : property.group(3), dataType, dataType.endsWith("?"), null,
                inner.equals(type) ? List.of() : fields(inner, depth + 1)));
        });
        return fields;
    }
}
