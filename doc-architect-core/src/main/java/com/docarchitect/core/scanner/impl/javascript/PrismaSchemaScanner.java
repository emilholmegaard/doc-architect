package com.docarchitect.core.scanner.impl.javascript;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.scanner.base.AbstractSourceScanner;
import com.docarchitect.core.util.Technologies;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Finds the tables in Prisma schemas.
 */
public class PrismaSchemaScanner extends AbstractSourceScanner {

    private static final Pattern MODEL = Pattern.compile("^model\\s+(\\w+)\\s*\\{(.*?)^}", Pattern.MULTILINE | Pattern.DOTALL);
    private static final Pattern FIELD = Pattern.compile("^\\s*(\\w+)\\s+(\\w+)(\\[])?(\\?)?(.*)$");
    private static final Pattern INDEX = Pattern.compile("@@(unique|index)\\(\\s*(?:fields:\\s*)?\\[([^\\]]+)]");
    private static final Pattern MAPPED_TABLE = Pattern.compile("@@map\\(\\s*(?:name:\\s*)?\"([^\"]+)\"");
    private static final Pattern MAPPED_COLUMN = Pattern.compile("@map\\(\\s*(?:name:\\s*)?\"([^\"]+)\"");
    private static final Pattern RELATION_FIELDS = Pattern.compile("@relation\\(.*fields:\\s*\\[([^\\]]+)]");
    private static final Pattern COMPOUND_KEY = Pattern.compile("@@id\\(\\s*(?:fields:\\s*)?\\[([^\\]]+)]");
    private static final Set<String> SCALARS =
        Set.of("String", "Boolean", "Int", "BigInt", "Float", "Decimal", "DateTime", "Json", "Bytes", "Unsupported");
    private static final Pattern ENUM = Pattern.compile("^enum\\s+(\\w+)", Pattern.MULTILINE);

    @Override
    public String getId() {
        return "prisma-schema";
    }

    @Override
    public String getDisplayName() {
        return "Prisma Schema Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.JAVASCRIPT, Technologies.TYPESCRIPT);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.prisma");
    }

    @Override
    protected String technology() {
        return "Prisma";
    }

    @Override
    protected boolean isRelevant(String content) {
        return content.contains("model ");
    }

    @Override
    protected void read(String path, String content, Findings findings) {
        String text = content.replaceAll("(?m)^\\s*//.*$|\\s//.*$", "");
        Set<String> enums = ENUM.matcher(text).results().map(match -> match.group(1)).collect(Collectors.toSet());
        MODEL.matcher(text).results().forEach(model -> {
            String body = model.group(2);
            Matcher mapped = MAPPED_TABLE.matcher(body);
            String table = mapped.find() ? mapped.group(1) : model.group(1);
            Matcher compound = COMPOUND_KEY.matcher(body);
            String primaryKey = compound.find() ? compound.group(1).replaceAll("\\s+", " ").trim() : null;
            List<DataEntity.Field> fields = new ArrayList<>();
            for (String line : body.split("\n")) {
                Matcher field = FIELD.matcher(line);
                if (!field.matches()) {
                    continue;
                }
                String attributes = field.group(5);
                Matcher relation = RELATION_FIELDS.matcher(attributes);
                if (relation.find()) {
                    findings.reference(table, relation.group(1).trim(), field.group(2));
                } else if (SCALARS.contains(field.group(2)) || enums.contains(field.group(2))) {
                    Matcher column = MAPPED_COLUMN.matcher(attributes);
                    String name = column.find() ? column.group(1) : field.group(1);
                    fields.add(new DataEntity.Field(name, field.group(2) + (field.group(3) == null ? "" : "[]"),
                        field.group(4) != null, null));
                    if (attributes.matches(".*(?<!@)@unique\\b.*")) {
                        findings.index(table, List.of(name), true);
                    }
                    if (attributes.matches(".*@id\\b.*")) {
                        primaryKey = name;
                    }
                }
            }
            INDEX.matcher(body).results().forEach(index -> findings.index(table, Pattern.compile(",").splitAsStream(index.group(2).replaceAll("\\([^)]*\\)", ""))
                .map(String::strip).filter(name -> !name.isEmpty()).toList(), index.group(1).equals("unique")));
            findings.table(table, model.group(1), "table", fields, primaryKey, "Prisma model: " + model.group(1));
        });
    }
}
