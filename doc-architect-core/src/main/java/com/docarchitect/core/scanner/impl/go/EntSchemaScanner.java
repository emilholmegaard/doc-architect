package com.docarchitect.core.scanner.impl.go;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractSourceScanner;
import com.docarchitect.core.scanner.base.CallChain;
import com.docarchitect.core.scanner.base.SourceText;
import com.docarchitect.core.scanner.base.TableNames;
import com.docarchitect.core.util.Technologies;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds tables in schemas of ent, with the edges between them and their indexes.
 */
public class EntSchemaScanner extends AbstractSourceScanner {

    private static final Pattern SCHEMA = Pattern.compile("(?m)^\\s*(?:type\\s+)?(\\w+)\\s+struct\\s*\\{\\s*ent\\.Schema\\b");
    private static final Pattern METHOD = Pattern.compile("(?m)^func\\s*\\(\\s*(?:\\w+\\s+)?\\*?(\\w+)\\s*\\)\\s*(Fields|Edges|Indexes|Annotations)\\s*\\([^{]*(\\{)");
    private static final Pattern PART = Pattern.compile("\\b(field|edge|index)\\.(?=[A-Z])");
    private static final Pattern TABLE = Pattern.compile("\\bTable:\\s*\"([^\"]+)\"");
    private static final String ID = "id";

    private record Edge(String source, boolean isInverse, String name, String target, CallChain chain) {
    }

    private record Table(String name, String path, List<DataEntity.Field> fields) {
    }

    private final Map<String, Table> tables = new TreeMap<>();
    private final List<Edge> edges = new ArrayList<>();

    @Override
    public String getId() {
        return "ent-schema";
    }

    @Override
    public String getDisplayName() {
        return "Ent Schema Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.GO, Technologies.GOLANG);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/schema/**/*.go");
    }

    @Override
    protected String technology() {
        return "ent";
    }

    @Override
    public ScanResult scan(ScanContext context) {
        tables.clear();
        edges.clear();
        return super.scan(context);
    }

    @Override
    protected boolean isRelevant(String content) {
        return content.contains("entgo.io/ent") || content.contains("facebook/ent");
    }

    @Override
    protected void read(String path, String content, Findings findings) {
        String text = SourceText.withoutComments(content);
        SCHEMA.matcher(text).results().forEach(type -> tables.putIfAbsent(type.group(1),
            new Table(TableNames.plural(TableNames.snake(type.group(1))), path, new ArrayList<>())));
        Matcher method = METHOD.matcher(text);
        while (method.find()) {
            String type = method.group(1);
            int close = SourceText.closing(text, method.start(3));
            if (!tables.containsKey(type) || close < 0) {
                continue;
            }
            String body = text.substring(method.start(3), close);
            Matcher table = TABLE.matcher(body);
            if (method.group(2).equals("Annotations") && table.find()) {
                tables.put(type, new Table(table.group(1), path, tables.get(type).fields()));
            }
            Matcher part = PART.matcher(body);
            int position = 0;
            while (part.find(position)) {
                CallChain chain = CallChain.read(body, part.end());
                position = Math.max(part.end(), chain.end());
                if (!chain.calls().isEmpty()) {
                    read(type, part.group(1), chain, findings);
                }
            }
        }
    }

    private void read(String type, String kind, CallChain chain, Findings findings) {
        CallChain.Call call = chain.calls().getFirst();
        switch (kind) {
            case "field" -> call.text(0).ifPresent(name -> {
                String column = chain.call("StorageKey").flatMap(key -> key.text(0)).orElse(name);
                tables.get(type).fields().add(new DataEntity.Field(column, call.name(), chain.call("Optional").isPresent() || chain.call("Nillable").isPresent(), null));
                if (chain.call("Unique").isPresent()) {
                    edges.add(new Edge(type, false, null, column, chain));
                }
            });
            case "edge" -> call.text(0).filter(name -> call.arguments().size() > 1).ifPresent(name ->
                edges.add(new Edge(type, call.name().equals("From"), name, call.arguments().get(1).replaceAll("\\.Type$", ""), chain)));
            default -> edges.add(new Edge(type, false, null, null, chain));
        }
    }

    @Override
    protected void finish(Findings findings) {
        tables.forEach((type, table) -> {
            List<DataEntity.Field> fields = new ArrayList<>(table.fields());
            if (fields.stream().noneMatch(field -> field.name().equals(ID))) {
                fields.addFirst(new DataEntity.Field(ID, "Int", false, null));
            }
            findings.in(table.path());
            findings.table(table.name(), type, "table", fields, ID, "Ent schema: " + type);
        });
        for (Edge edge : edges) {
            String source = tables.get(edge.source()).name();
            if (edge.name() == null) {
                List<String> columns = edge.target() != null ? List.of(edge.target())
                    : edge.chain().calls().getFirst().arguments().stream().flatMap(name -> SourceText.literal(name).stream()).toList();
                findings.index(source, columns, edge.target() != null || edge.chain().call("Unique").isPresent());
                continue;
            }
            if (!tables.containsKey(edge.target())) {
                continue;
            }
            String target = tables.get(edge.target()).name();
            boolean isUnique = edge.chain().call("Unique").isPresent();
            String field = edge.chain().call("Field").flatMap(call -> call.text(0)).orElse(null);
            boolean hasInverse = edges.stream().anyMatch(other -> other.isInverse() && other.source().equals(edge.target())
                && other.chain().call("Ref").flatMap(call -> call.text(0)).filter(edge.name()::equals).isPresent());
            if (isUnique && (edge.isInverse() || !hasInverse)) {
                // The row that has one of the others holds the key
                findings.reference(source, field != null ? field : edge.name() + "_id", target);
            } else if (!edge.isInverse() && !hasInverse) {
                findings.reference(target, TableNames.snake(edge.source()) + "_" + edge.name(), source);
            } else if (edge.isInverse() && edges.stream().anyMatch(other -> !other.isInverse() && other.name() != null && other.source().equals(edge.target())
                && other.chain().call("Unique").isEmpty() && edge.chain().call("Ref").flatMap(call -> call.text(0)).filter(other.name()::equals).isPresent())) {
                // Both sides have many, so there is a table between them
                String between = TableNames.snake(edge.target()) + "_" + edge.chain().call("Ref").flatMap(call -> call.text(0)).orElse("");
                findings.in(tables.get(edge.source()).path());
                findings.table(between, between, "table", List.of(), null, "Connects " + source + " and " + target);
                findings.reference(between, TableNames.snake(edge.source()) + "_id", source);
                findings.reference(between, TableNames.snake(edge.target()) + "_id", target);
            }
        }
    }
}
