package com.docarchitect.core.scanner.impl.javascript;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.scanner.base.AbstractSourceScanner;
import com.docarchitect.core.scanner.base.SourceText;
import com.docarchitect.core.util.Technologies;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the tables in TypeScript code: classes with decorators, as in TypeORM, MikroORM, Sequelize and Mongoose for NestJS,
 * and the tables of Drizzle.
 */
public class TypeScriptEntityScanner extends AbstractSourceScanner {

    private static final Pattern TABLE = Pattern.compile("@(Entity|Table|Schema|ViewEntity)\\s*\\(");
    private static final Pattern CLASS = Pattern.compile("\\bclass\\s+(\\w+)");
    private static final Pattern NAME = Pattern.compile("\\b(?:name|tableName|collection)\\s*:\\s*[\"'`]([^\"'`]+)[\"'`]");
    /** The decorators before a field, and the field itself. */
    private static final Pattern DECORATOR = Pattern.compile("\\G\\s*@(\\w+)\\s*(\\()?");
    private static final Pattern FIELD = Pattern.compile(
        "\\G\\s*(?:(?:public|private|protected|readonly|declare|static)\\s+)*(\\w+)\\s*([?!])?\\s*:\\s*([^;=\\n]+)");
    private static final Pattern COLUMN = Pattern.compile("\\w*Column|Property|PrimaryKey|Prop|ManyToOne|OneToOne|BelongsTo|ForeignKey|\\w*Enum");
    private static final Pattern TO_ONE = Pattern.compile("ManyToOne|OneToOne|ForeignKey\\w*");
    private static final Pattern TARGET = Pattern.compile("=>\\s*(\\w+)|^\\s*[\"'`](\\w+)[\"'`]");
    private static final Pattern PRIMARY = Pattern.compile("\\bprimary(?:Key)?\\s*:\\s*true");
    private static final Pattern NULLABLE = Pattern.compile("\\bnullable\\s*:\\s*true|\\ballowNull\\s*:\\s*true");

    private static final Pattern DRIZZLE = Pattern.compile("(\\w+)\\s*=\\s*(?:\\w+\\.)?(?:pg|mysql|sqlite|\\w*[cC]reate)?Table\\s*\\(");
    private static final Pattern DRIZZLE_FIELD = Pattern.compile("^(\\w+)\\s*:\\s*(?:\\w+\\.)?(\\w+)\\s*\\((?:\\s*[\"'`]([^\"'`]+)[\"'`])?");
    private static final Pattern DRIZZLE_TARGET = Pattern.compile("\\.references\\(\\s*\\(\\s*\\)[^=]*=>\\s*(\\w+)\\.");

    @Override
    public String getId() {
        return "typescript-entities";
    }

    @Override
    public String getDisplayName() {
        return "TypeScript Entity Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.JAVASCRIPT, Technologies.TYPESCRIPT);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.ts");
    }

    @Override
    protected String technology() {
        return "TypeScript";
    }

    @Override
    protected boolean isRelevant(String content) {
        return TABLE.matcher(content).find() || content.contains("drizzle-orm") && content.contains("Table(");
    }

    @Override
    protected void read(String path, String content, Findings findings) {
        String text = SourceText.withoutComments(content);
        Matcher table = TABLE.matcher(text);
        while (table.find()) {
            readClass(text, table, findings);
        }
        if (content.contains("drizzle-orm")) {
            Matcher drizzle = DRIZZLE.matcher(text);
            while (drizzle.find()) {
                readDrizzle(drizzle.group(1), SourceText.arguments(text, drizzle.end() - 1), findings);
            }
        }
    }

    private static void readClass(String text, Matcher table, Findings findings) {
        int close = SourceText.closing(text, table.end() - 1);
        Matcher type = CLASS.matcher(text);
        if (close < 0 || !type.find(close)) {
            return;
        }
        int body = text.indexOf('{', type.end());
        if (body < 0) {
            return;
        }
        List<String> arguments = SourceText.arguments(text, table.end() - 1);
        String options = String.join(",", arguments);
        Matcher named = NAME.matcher(options);
        String name = arguments.stream().findFirst().flatMap(SourceText::literal)
            .orElseGet(() -> named.find() ? named.group(1) : type.group(1));
        int end = SourceText.blockEnd(text, body + 1);
        Map<String, DataEntity.Field> fields = new LinkedHashMap<>();
        List<String> primaryKey = new ArrayList<>();
        int position = body + 1;
        while (position < end) {
            int next = text.indexOf('@', position);
            if (next < 0 || next >= end) {
                break;
            }
            position = readField(text, next, name, fields, primaryKey, findings);
        }
        // Classes with the same decorators but without columns are not tables
        if (!fields.isEmpty()) {
            findings.table(name, type.group(1), table.group(1).equals("Schema") ? "collection" : "table",
                List.copyOf(fields.values()), primaryKey.isEmpty() ? null : String.join(", ", primaryKey), "Entity class: " + type.group(1));
        }
    }

    /** Reads the decorators at a position and the field after them, and returns where to go on. */
    private static int readField(
        String text, int start, String table, Map<String, DataEntity.Field> fields, List<String> primaryKey, Findings findings
    ) {
        int position = start;
        boolean isColumn = false;
        boolean isPrimary = false;
        boolean isNullable = false;
        String target = null;
        Matcher decorator = DECORATOR.matcher(text);
        while (decorator.find(position)) {
            String arguments = "";
            position = decorator.end();
            if (decorator.group(2) != null) {
                int close = SourceText.closing(text, decorator.end() - 1);
                if (close < 0) {
                    return text.length();
                }
                arguments = text.substring(decorator.end(), close);
                position = close + 1;
            }
            String kind = decorator.group(1);
            if (COLUMN.matcher(kind).matches()) {
                isColumn = true;
                isPrimary |= kind.startsWith("Primary") || PRIMARY.matcher(arguments).find();
                isNullable |= NULLABLE.matcher(arguments).find();
                Matcher reference = TARGET.matcher(arguments);
                if (TO_ONE.matcher(kind).matches() && reference.find()) {
                    target = reference.group(1) != null ? reference.group(1) : reference.group(2);
                }
            }
        }
        Matcher field = FIELD.matcher(text);
        if (!isColumn || !field.find(position)) {
            return Math.max(position, start + 1);
        }
        String dataType = field.group(3).trim();
        fields.put(field.group(1), new DataEntity.Field(field.group(1), dataType,
            isNullable || "?".equals(field.group(2)) || dataType.contains("| null"), null));
        if (isPrimary) {
            primaryKey.add(field.group(1));
        }
        if (target != null) {
            findings.reference(table, field.group(1), target);
        }
        return field.end();
    }

    private static void readDrizzle(String variable, List<String> arguments, Findings findings) {
        if (arguments.size() < 2 || !arguments.get(1).startsWith("{")) {
            return;
        }
        String table = SourceText.literal(arguments.getFirst()).orElse(variable);
        List<DataEntity.Field> fields = new ArrayList<>();
        String primaryKey = null;
        for (String entry : SourceText.arguments(arguments.get(1), 0)) {
            Matcher field = DRIZZLE_FIELD.matcher(entry);
            if (!field.find()) {
                continue;
            }
            String name = field.group(3) != null ? field.group(3) : field.group(1);
            boolean isPrimary = entry.contains(".primaryKey(");
            fields.add(new DataEntity.Field(name, field.group(2), !isPrimary && !entry.contains(".notNull("), null));
            primaryKey = isPrimary ? name : primaryKey;
            Matcher target = DRIZZLE_TARGET.matcher(entry);
            if (target.find()) {
                findings.reference(table, name, target.group(1));
            }
        }
        findings.table(table, variable, "table", fields, primaryKey, "Drizzle table: " + variable);
    }
}
