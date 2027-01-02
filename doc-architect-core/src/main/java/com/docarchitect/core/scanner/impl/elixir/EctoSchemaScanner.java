package com.docarchitect.core.scanner.impl.elixir;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.scanner.base.AbstractSourceScanner;
import com.docarchitect.core.scanner.base.SourceText;
import com.docarchitect.core.util.Technologies;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the tables in Ecto schemas.
 */
public class EctoSchemaScanner extends AbstractSourceScanner {

    private static final Pattern MODULE = Pattern.compile("^\\s*defmodule\\s+([\\w.]+)", Pattern.MULTILINE);
    private static final Pattern TABLE = Pattern.compile("^( *)schema[\\s(]+\"([\\w.]+)\"\\)?\\s+do\\s*$(.*?)^\\1end\\b", Pattern.MULTILINE | Pattern.DOTALL);
    private static final Pattern FIELD = Pattern.compile(
        "^\\s*(field|embeds_one|embeds_many)[\\s(]+:(\\w+)\\??(?:\\s*,\\s*([^\\n]+?))?\\)?\\s*$", Pattern.MULTILINE);
    private static final Pattern BELONGS_TO = Pattern.compile("^\\s*belongs_to[\\s(]+:(\\w+)\\s*,\\s*([\\w.]+)([^\\n]*)", Pattern.MULTILINE);
    private static final Pattern KEY_NAME = Pattern.compile("foreign_key:\\s*:(\\w+)");
    private static final Pattern TIMESTAMPS = Pattern.compile("^\\s*timestamps\\b", Pattern.MULTILINE);
    private static final Pattern PRIMARY_KEY = Pattern.compile("@primary_key\\s+(?:\\{:(\\w+)\\s*,\\s*([^,]+)|(false))");

    @Override
    public String getId() {
        return "ecto-schemas";
    }

    @Override
    public String getDisplayName() {
        return "Ecto Schema Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.ELIXIR);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of("**/*.ex");
    }

    @Override
    protected String technology() {
        return "Ecto";
    }

    @Override
    protected boolean isRelevant(String content) {
        return content.contains("schema \"") || content.contains("schema(\"");
    }

    @Override
    protected void read(String path, String content, Findings findings) {
        String text = content.replaceAll("(?m)^\\s*#.*$", "");
        TABLE.matcher(text).results().forEach(schema -> {
            String before = text.substring(0, schema.start());
            String module = MODULE.matcher(before).results().map(match -> match.group(1))
                .reduce((first, second) -> second).orElse(schema.group(2));
            String table = schema.group(2);
            String body = schema.group(3);
            List<DataEntity.Field> fields = new ArrayList<>();
            String primaryKey = "id";
            Matcher key = PRIMARY_KEY.matcher(before);
            boolean hasKey = key.find();
            if (hasKey && key.group(3) != null) {
                primaryKey = null;
            } else {
                primaryKey = hasKey ? key.group(1) : primaryKey;
                fields.add(new DataEntity.Field(primaryKey, hasKey ? key.group(2).trim() : ":id", false, null));
            }
            for (MatchResult field : FIELD.matcher(body).results().toList()) {
                String type = field.group(1).equals("field")
                    ? field.group(3) == null ? ":string" : SourceText.split(field.group(3)).getFirst() : "embedded";
                fields.add(new DataEntity.Field(field.group(2), type.replaceAll("^:", ""), true, null));
                if (field.group(3) != null && field.group(3).contains("primary_key: true")) {
                    primaryKey = primaryKey == null ? field.group(2) : primaryKey + ", " + field.group(2);
                }
            }
            BELONGS_TO.matcher(body).results().forEach(reference -> {
                Matcher name = KEY_NAME.matcher(reference.group(3));
                String column = name.find() ? name.group(1) : reference.group(1) + "_id";
                fields.add(new DataEntity.Field(column, "reference", true, null));
                findings.reference(table, column, reference.group(2));
            });
            if (TIMESTAMPS.matcher(body).find()) {
                fields.add(new DataEntity.Field("inserted_at", "naive_datetime", false, null));
                fields.add(new DataEntity.Field("updated_at", "naive_datetime", false, null));
            }
            findings.table(table, module, "table", fields, primaryKey, "Ecto schema: " + module);
        });
    }
}
