package com.docarchitect.core.scanner.impl.rust;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.scanner.base.AbstractSourceScanner;
import com.docarchitect.core.scanner.base.SourceText;
import com.docarchitect.core.util.Technologies;

import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the tables in the {@code table!} macros of Diesel.
 */
public class DieselSchemaScanner extends AbstractSourceScanner {

    private static final Pattern TABLE = Pattern.compile("\\btable!\\s*\\{");
    private static final Pattern HEADER = Pattern.compile("(?:\\w+\\.)?(\\w+)\\s*(?:\\(([^)]*)\\))?\\s*\\{");
    private static final Pattern COLUMN = Pattern.compile("^\\s*(?:r#)?(\\w+)\\s*->\\s*(.+?),?\\s*$", Pattern.MULTILINE);
    private static final Pattern NAME = Pattern.compile("#\\[sql_name\\s*=\\s*\"(\\w+)\"]\\s*");
    private static final Pattern JOIN = Pattern.compile("\\bjoinable!\\s*\\(\\s*(\\w+)\\s*->\\s*(\\w+)\\s*\\(\\s*(\\w+)\\s*\\)");

    @Override
    public String getId() {
        return "diesel-schema";
    }

    @Override
    public String getDisplayName() {
        return "Diesel Schema Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.RUST);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.rs");
    }

    @Override
    protected String technology() {
        return "Diesel";
    }

    @Override
    protected boolean isRelevant(String content) {
        return content.contains("table!");
    }

    @Override
    protected void read(String path, String content, Findings findings) {
        String text = RustText.clean(content);
        TABLE.matcher(text).results().forEach(table -> {
            Matcher header = HEADER.matcher(text);
            if (!header.find(table.end())) {
                return;
            }
            int end = SourceText.blockEnd(text, header.end());
            String body = NAME.matcher(text.substring(header.end(), end)).replaceAll("");
            List<DataEntity.Field> fields = COLUMN.matcher(body).results().map(column -> {
                boolean isNullable = column.group(2).startsWith("Nullable<");
                return new DataEntity.Field(column.group(1),
                    isNullable ? column.group(2).replaceAll("^Nullable<(.*)>$", "$1") : column.group(2), isNullable, null);
            }).toList();
            findings.table(header.group(1), header.group(1), "table", fields,
                header.group(2) == null ? "id" : header.group(2).trim(), "Diesel table");
        });
        JOIN.matcher(text).results().forEach(join -> findings.reference(join.group(1), join.group(3), join.group(2)));
    }
}
