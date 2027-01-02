package com.docarchitect.core.scanner.impl.schema;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;
import com.docarchitect.core.scanner.base.SourceText;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The tables after all SQL files of a directory have run in order. Later files add, rename and remove columns, keys and tables.
 */
public final class SqlTables {

    /** A name with or without quotes and schema, for example {@code public."users"}. The group is the last part. */
    private static final String NAME = "(?:[\"`\\[]?\\w+[\"`\\]]?\\.)*[\"`\\[]?(\\w+)[\"`\\]]?";
    private static final int FLAGS = Pattern.CASE_INSENSITIVE;
    private static final Pattern STATEMENT = Pattern.compile(
        "\\bCREATE\\s+(?:UNLOGGED\\s+|TEMP(?:ORARY)?\\s+)?TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?(?!AS\\b)" + NAME
            + "(?:\\s+(?!AS\\b)[\\w'{}]+)*\\s*(\\()"
            + "|\\bALTER\\s+TABLE\\s+(?:IF\\s+EXISTS\\s+)?(?:ONLY\\s+)?" + NAME + "\\s+([^;]+)"
            + "|\\bDROP\\s+TABLE\\s+(?:IF\\s+EXISTS\\s+)?([^;]+)"
            + "|\\bCREATE\\s+(UNIQUE\\s+)?(?:(?:NON)?CLUSTERED\\s+)?INDEX\\s+(?:CONCURRENTLY\\s+)?(?:IF\\s+NOT\\s+EXISTS\\s+)?(?:(?!ON\\b)[^\\s(]+\\s+)?"
            + "ON\\s+(?:ONLY\\s+)?" + NAME + "\\s*(?:USING\\s+\\w+\\s*)?(\\()", FLAGS);
    private static final Pattern UNIQUE_KEY = Pattern.compile("\\bUNIQUE\\s*(?:(?:KEY|INDEX)\\s*)?(?:[\"`\\[]?\\w+[\"`\\]]?\\s*)?\\(([^)]+)\\)", FLAGS);
    private static final Pattern PLAIN_KEY = Pattern.compile("^(?:INDEX|KEY)\\s+(?:\\S+\\s*)?\\((.+)\\)", FLAGS);
    private static final Pattern IS_UNIQUE = Pattern.compile("\\bUNIQUE\\b", FLAGS);
    private static final Pattern TEMPORARY = Pattern.compile("^CREATE\\s+TEMP", FLAGS);
    /** Parts of a table that are not columns. {@code KEY name (column)} is an index, but {@code key VARCHAR(10)} is a column. */
    private static final Pattern NOT_A_COLUMN = Pattern.compile(
        "^(?:PRIMARY\\s+KEY|FOREIGN\\s+KEY|CONSTRAINT|UNIQUE\\b|CHECK\\b|EXCLUDE\\b|LIKE\\b|PROJECTION\\b|PERIOD\\s+FOR"
            + "|(?:FULLTEXT|SPATIAL)\\b|(?:INDEX|KEY)\\s+(?:\\S+\\s*)?\\([^)0-9])", FLAGS);
    private static final Pattern COLUMN = Pattern.compile("^[\"`\\[]?(\\w+)[\"`\\]]?\\s+[\"`\\[]?(\\w+(?:\\s*\\([^)]*\\))?)");
    private static final Pattern NOT_NULL = Pattern.compile("\\bNOT\\s+NULL\\b|\\bPRIMARY\\s+KEY\\b", FLAGS);
    private static final Pattern IS_PRIMARY = Pattern.compile("\\bPRIMARY\\s+KEY\\b", FLAGS);
    private static final Pattern PRIMARY_KEY = Pattern.compile("\\bPRIMARY\\s+KEY\\s*(?:(?:NON)?CLUSTERED\\s*)?\\(([^)]+)\\)", FLAGS);
    private static final Pattern FOREIGN_KEY = Pattern.compile(
        "\\bFOREIGN\\s+KEY\\s*(?:\\w+\\s*)?\\(([^)]+)\\)\\s*REFERENCES\\s+" + NAME + "(?:\\s*\\(([^)]+)\\))?", FLAGS);
    private static final Pattern REFERENCES = Pattern.compile("\\bREFERENCES\\s+" + NAME + "(?:\\s*\\(([^)]+)\\))?", FLAGS);
    private static final Pattern ADD = Pattern.compile("^ADD\\s+(?:COLUMN\\s+)?(?:IF\\s+NOT\\s+EXISTS\\s+)?(.*)", FLAGS | Pattern.DOTALL);
    private static final Pattern DROP = Pattern.compile(
        "^DROP\\s+(?!CONSTRAINT|INDEX|PRIMARY|FOREIGN|KEY|CHECK)(?:COLUMN\\s+)?(?:IF\\s+EXISTS\\s+)?" + NAME, FLAGS);
    private static final Pattern DROP_KEY = Pattern.compile(
        "^DROP\\s+(?:CONSTRAINT|FOREIGN\\s+KEY)\\s+(?:IF\\s+EXISTS\\s+)?" + NAME, FLAGS);
    private static final Pattern CONSTRAINT = Pattern.compile("\\bCONSTRAINT\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?" + NAME, FLAGS);
    private static final Pattern RENAME = Pattern.compile("^RENAME\\s+(?:COLUMN\\s+)?" + NAME + "\\s+TO\\s+" + NAME, FLAGS);
    private static final Pattern RENAME_TABLE = Pattern.compile("^RENAME\\s+TO\\s+" + NAME, FLAGS);
    /** Everything after this takes the migration back. */
    private static final Pattern UNDO = Pattern.compile("(?im)^\\s*--\\s*(?:\\+goose\\s+down|\\+migrate\\s+down|migrate:down|//@undo)\\b.*", Pattern.DOTALL);
    private static final Pattern COMMENT = Pattern.compile("--[^\\n]*|/\\*.*?\\*/", Pattern.DOTALL);

    private record Key(String column, String target, String targetColumn, String constraint) {

        private boolean hasName(String table, String name) {
            // PostgreSQL gives this name to a key without one
            return name.equalsIgnoreCase(constraint == null ? table + "_" + column.replace(", ", "_") + "_fkey" : constraint);
        }
    }

    private static final class Table {
        private final String source;
        private String name;
        private final Map<String, DataEntity.Field> fields = new LinkedHashMap<>();
        private final Set<Key> keys = new LinkedHashSet<>();
        private String primaryKey;
        private final Set<DataEntity.Index> indexes = new LinkedHashSet<>();

        private Table(String source, String name) {
            this.source = source;
            this.name = name;
        }
    }

    private final Map<String, Table> tables = new LinkedHashMap<>();

    /**
     * Runs a file.
     *
     * @param source path of the file, relative to the project
     * @param content SQL
     * @param canDrop false if the file can be a script that cleans up, instead of a step in the history of the database
     */
    public void run(String source, String content, boolean canDrop) {
        String sql = COMMENT.matcher(UNDO.matcher(content).replaceFirst("")).replaceAll("");
        Matcher statement = STATEMENT.matcher(sql);
        int position = 0;
        while (statement.find(position)) {
            position = statement.end();
            if (statement.group(1) != null) {
                int close = SourceText.closing(sql, statement.start(2));
                if (close > 0 && !TEMPORARY.matcher(statement.group()).find()) {
                    create(source, statement.group(1), sql.substring(statement.end(), close));
                    position = close;
                }
            } else if (statement.group(3) != null) {
                Table table = tables.get(key(statement.group(3)));
                if (table != null) {
                    SourceText.split(statement.group(4)).forEach(change -> alter(table, change));
                }
            } else if (statement.group(7) != null) {
                Table table = tables.get(key(statement.group(7)));
                int close = SourceText.closing(sql, statement.start(8));
                if (table != null && close > 0) {
                    index(table, sql.substring(statement.end(), close), statement.group(6) != null);
                    position = close;
                }
            } else if (canDrop) {
                Matcher name = Pattern.compile(NAME).matcher(statement.group(5));
                for (String part : statement.group(5).split(",")) {
                    if (name.reset(part.trim()).lookingAt()) {
                        tables.remove(key(name.group(1)));
                    }
                }
            }
        }
    }

    private void create(String source, String name, String body) {
        Table table = new Table(source, name);
        SourceText.split(body).forEach(part -> add(table, part));
        if (table.primaryKey == null) {
            table.primaryKey = table.fields.values().stream().map(DataEntity.Field::name)
                .filter("id"::equalsIgnoreCase).findFirst().orElse(null);
        }
        tables.putIfAbsent(key(name), table);
    }

    private static void add(Table table, String part) {
        Matcher foreign = FOREIGN_KEY.matcher(part);
        if (foreign.find()) {
            table.keys.add(new Key(names(foreign.group(1)), foreign.group(2), foreign.group(3) == null ? "id" : names(foreign.group(3)), constraint(part)));
            return;
        }
        Matcher primary = PRIMARY_KEY.matcher(part);
        if (NOT_A_COLUMN.matcher(part).find()) {
            Matcher unique = UNIQUE_KEY.matcher(part);
            Matcher plain = PLAIN_KEY.matcher(part);
            if (primary.find()) {
                table.primaryKey = names(primary.group(1));
            } else if (unique.find()) {
                index(table, unique.group(1), true);
            } else if (plain.find()) {
                index(table, plain.group(1), false);
            }
            return;
        }
        Matcher column = COLUMN.matcher(part);
        if (!column.find()) {
            return;
        }
        String name = column.group(1);
        table.fields.putIfAbsent(key(name), new DataEntity.Field(name, column.group(2), !NOT_NULL.matcher(part).find(), null));
        if (IS_PRIMARY.matcher(part).find()) {
            table.primaryKey = name;
        }
        if (IS_UNIQUE.matcher(part).find()) {
            index(table, name, true);
        }
        Matcher reference = REFERENCES.matcher(part);
        if (reference.find()) {
            table.keys.add(new Key(name, reference.group(1), reference.group(2) == null ? "id" : names(reference.group(2)), constraint(part)));
        }
    }

    /** Expressions such as {@code lower(email)} count as the column in them. */
    private static void index(Table table, String columns, boolean unique) {
        List<String> names = SourceText.split(columns).stream().map(column -> column.replaceAll("^\\(*\\s*\\w+\\s*\\(", "").replaceAll("[\"`\\[\\]()]", "").strip().split("[\\s:]")[0])
            .filter(name -> !name.isEmpty()).toList();
        if (!names.isEmpty()) {
            table.indexes.add(new DataEntity.Index(names, unique));
        }
    }

    private void alter(Table table, String change) {
        Matcher renamedTable = RENAME_TABLE.matcher(change);
        Matcher renamed = RENAME.matcher(change);
        Matcher dropped = DROP.matcher(change);
        Matcher droppedKey = DROP_KEY.matcher(change);
        Matcher added = ADD.matcher(change);
        if (renamedTable.find()) {
            String old = key(table.name);
            tables.remove(old);
            table.name = renamedTable.group(1);
            tables.put(key(table.name), table);
            tables.values().forEach(other -> replaceKeys(other, k -> key(k.target()).equals(old)
                ? new Key(k.column(), table.name, k.targetColumn(), k.constraint()) : k));
        } else if (renamed.find()) {
            DataEntity.Field field = table.fields.remove(key(renamed.group(1)));
            if (field != null) {
                String name = renamed.group(2);
                table.fields.put(key(name), new DataEntity.Field(name, field.dataType(), field.nullable(), field.description()));
                table.primaryKey = field.name().equals(table.primaryKey) ? name : table.primaryKey;
                replaceKeys(table, k -> k.column().equalsIgnoreCase(field.name()) ? new Key(name, k.target(), k.targetColumn(), k.constraint()) : k);
            }
        } else if (dropped.find()) {
            String name = dropped.group(1);
            table.fields.remove(key(name));
            table.keys.removeIf(k -> k.column().equalsIgnoreCase(name));
        } else if (droppedKey.find()) {
            table.keys.removeIf(k -> k.hasName(table.name, droppedKey.group(1)));
        } else if (added.find()) {
            String part = added.group(1).trim();
            if (part.startsWith("(") && part.endsWith(")")) {
                SourceText.split(part.substring(1, part.length() - 1)).forEach(one -> add(table, one));
            } else {
                add(table, part);
            }
        }
    }

    private static void replaceKeys(Table table, java.util.function.UnaryOperator<Key> change) {
        List<Key> changed = table.keys.stream().map(change).toList();
        table.keys.clear();
        table.keys.addAll(changed);
    }

    /**
     * Returns the tables.
     *
     * @return one entity for each table that is left
     */
    public List<DataEntity> entities() {
        return tables.values().stream().map(table -> new DataEntity(table.name, table.name, "table",
            new ArrayList<>(table.fields.values()), table.primaryKey, "Database table: " + table.name, List.copyOf(table.indexes), table.source)).toList();
    }

    /**
     * Returns the foreign keys.
     *
     * @param technology technology of the relationships
     * @return one relationship for each key
     */
    public List<Relationship> relationships(String technology) {
        List<Relationship> result = new ArrayList<>();
        for (Table table : tables.values()) {
            for (Key key : table.keys) {
                Table known = tables.get(key(key.target()));
                String target = known == null ? key.target() : known.name;
                result.add(new Relationship(table.name, target, RelationshipType.DEPENDS_ON,
                    "Foreign key: " + table.name + "." + key.column() + " -> " + target + "." + key.targetColumn(), technology));
            }
        }
        return result.stream().distinct().toList();
    }

    private static String constraint(String part) {
        Matcher name = CONSTRAINT.matcher(part);
        return name.find() ? name.group(1) : null;
    }

    private static String names(String list) {
        return String.join(", ", SourceText.split(list).stream().map(name -> name.replaceAll("[\"`\\[\\]]", "").split("\\s")[0]).toList());
    }

    private static String key(String name) {
        return Objects.requireNonNull(name).toLowerCase(Locale.ROOT);
    }
}
