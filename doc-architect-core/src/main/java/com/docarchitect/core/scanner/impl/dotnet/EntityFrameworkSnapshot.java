package com.docarchitect.core.scanner.impl.dotnet;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;
import com.docarchitect.core.scanner.base.CallChain;
import com.docarchitect.core.scanner.base.SourceText;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The current tables of a context of Entity Framework, from the snapshot that it writes next to the migrations.
 *
 * <p>The snapshot has everything that classes don't show: tables of libraries such as ASP.NET Core Identity, keys and columns that are only
 * configured, indexes, and the names in the database. Entity Framework writes it, so it always has the same form.</p>
 */
final class EntityFrameworkSnapshot {

    private static final Pattern CONTEXT = Pattern.compile("\\[DbContext\\(typeof\\((?:\\w+\\.)*(\\w+)\\)\\)]");
    private static final Pattern ENTITY = Pattern.compile("\\bmodelBuilder\\.(?:Shared)?(?:Type)?Entity\\s*(\\()");
    private static final Pattern CALL = Pattern.compile("(?<![\\w.])%s\\.(?=\\w)");
    private static final Pattern PROPERTY = Pattern.compile("^Property<(.+?)>\\(", Pattern.DOTALL);
    private static final Set<String> TEXTS = Set.of("string", "byte[]", "object");

    private static final class Entity {
        private final String type;
        private final Map<String, DataEntity.Field> fields = new LinkedHashMap<>();
        private final Map<String, String> columns = new LinkedHashMap<>();
        private final Set<DataEntity.Index> indexes = new LinkedHashSet<>();
        private final List<Key> keys = new ArrayList<>();
        private final List<Entity> owned = new ArrayList<>();
        private List<String> primaryKey = List.of();
        private String table;
        private String base;
        private String navigation;
        private boolean isList;
        private boolean isJson;
        private boolean isView;

        private Entity(String type) {
            this.type = type;
        }
    }

    private record Key(String target, List<String> fields, boolean unique) {
    }

    private final String context;
    private final Map<String, Entity> entities = new LinkedHashMap<>();

    private EntityFrameworkSnapshot(String context) {
        this.context = context;
    }

    /**
     * Reads a snapshot.
     *
     * @param content C# code
     * @return the snapshot, or empty if this is another file
     */
    static Optional<EntityFrameworkSnapshot> read(String content) {
        Matcher context = CONTEXT.matcher(content);
        if (!content.contains(": ModelSnapshot") || !context.find()) {
            return Optional.empty();
        }
        String text = SourceText.withoutComments(content);
        EntityFrameworkSnapshot snapshot = new EntityFrameworkSnapshot(context.group(1));
        ENTITY.matcher(text).results().forEach(start -> {
            List<String> arguments = SourceText.arguments(text, start.start(1));
            Optional<String> name = arguments.stream().findFirst().flatMap(SourceText::literal);
            if (name.isPresent()) {
                snapshot.readBlock(snapshot.entities.computeIfAbsent(name.get(), Entity::new), arguments.getLast());
            }
        });
        return Optional.of(snapshot);
    }

    /**
     * Returns the class of the context.
     *
     * @return name without namespace
     */
    String context() {
        return context;
    }

    /** Reads {@code b => { b.Property<int>("Id").HasColumnType("integer"); ... }}. */
    private void readBlock(Entity entity, String lambda) {
        int arrow = lambda.indexOf("=>");
        if (arrow < 0) {
            return;
        }
        String variable = lambda.substring(0, arrow).strip();
        Matcher call = Pattern.compile(CALL.pattern().formatted(Pattern.quote(variable))).matcher(lambda);
        int position = arrow;
        while (call.find(position)) {
            Matcher property = PROPERTY.matcher(lambda.substring(call.end(), Math.min(lambda.length(), call.end() + 300)));
            String type = property.find() ? property.group(1) : null;
            // The type in "Property<int>(" isn't part of the name of a method
            int start = type == null ? call.end() : call.end() + "Property<".length() + type.length() + 1;
            CallChain chain = type == null ? CallChain.read(lambda, start) : CallChain.read("Property" + lambda.substring(start), 0);
            position = Math.max(call.end(), type == null ? chain.end() : start + chain.end() - "Property".length());
            if (!chain.calls().isEmpty()) {
                read(entity, chain, type);
            }
        }
    }

    private void read(Entity entity, CallChain chain, String type) {
        CallChain.Call call = chain.calls().getFirst();
        List<String> names = call.arguments().stream().flatMap(name -> SourceText.literal(name).stream()).toList();
        switch (call.name()) {
            case "Property" -> names.stream().findFirst().ifPresent(name -> {
                String column = chain.call("HasColumnName").flatMap(text -> text.text(0)).orElse(name);
                boolean isNullable = type.endsWith("?") || TEXTS.contains(type) && chain.call("IsRequired").isEmpty();
                entity.columns.put(name, column);
                entity.fields.put(name, new DataEntity.Field(column, chain.call("HasColumnType").flatMap(text -> text.text(0)).orElse(type), isNullable, null));
            });
            case "HasKey" -> entity.primaryKey = names;
            case "HasIndex" -> entity.indexes.add(new DataEntity.Index(
                call.arguments().stream().findFirst().filter(first -> first.startsWith("new")).map(first ->
                    Pattern.compile("\"(\\w+)\"").matcher(first).results().map(name -> name.group(1)).toList()).orElse(names),
                chain.call("IsUnique").filter(unique -> !unique.arguments().contains("false")).isPresent()));
            case "ToTable" -> entity.table = names.isEmpty() ? null : names.getFirst();
            case "ToView" -> entity.isView = !names.isEmpty();
            case "ToJson" -> entity.isJson = true;
            case "HasBaseType" -> entity.base = names.isEmpty() ? null : names.getFirst();
            case "HasOne" -> names.stream().findFirst().ifPresent(target -> chain.call("HasForeignKey").ifPresent(key -> {
                List<String> fields = key.arguments().stream().flatMap(name -> SourceText.literal(name).stream()).toList();
                // One to one also names the class with the key
                boolean isOne = chain.call("WithOne").isPresent();
                entity.keys.add(new Key(target, isOne && fields.size() > 1 && fields.getFirst().contains(".") ? fields.subList(1, fields.size()) : fields, isOne));
            }));
            case "OwnsOne", "OwnsMany" -> {
                if (names.size() > 1) {
                    Entity owned = new Entity(names.getFirst());
                    owned.navigation = names.get(1);
                    owned.isList = call.name().equals("OwnsMany");
                    readBlock(owned, call.arguments().getLast());
                    entity.owned.add(owned);
                }
            }
            default -> { }
        }
    }

    private static String simple(String type) {
        // Tables between two others have a name without a class
        return type.replaceAll("[<\\[`].*", "").replaceAll(".*[.+]", "");
    }

    /** Classes that share a table with their base class are rows of that table. */
    private Entity root(Entity entity) {
        Entity current = entity;
        while (current.base != null && entities.containsKey(current.base) && (current.table == null || current.table.equals(entities.get(current.base).table))) {
            current = entities.get(current.base);
        }
        return current;
    }

    /**
     * Returns the tables.
     *
     * @param source file, relative to the project
     * @return one entity for each table, with the name of the class as its ID
     */
    List<DataEntity> tables(String source) {
        List<DataEntity> tables = new ArrayList<>();
        for (Entity entity : entities.values()) {
            if (root(entity) != entity || entity.isView || entity.fields.isEmpty() && entity.owned.isEmpty()) {
                continue;
            }
            List<DataEntity.Field> fields = new ArrayList<>(entity.fields.values());
            Set<DataEntity.Index> indexes = new LinkedHashSet<>(columns(entity));
            entities.values().stream().filter(other -> other != entity && root(other) == entity).forEach(other -> {
                other.fields.values().stream().filter(field -> fields.stream().noneMatch(own -> own.name().equals(field.name()))).forEach(fields::add);
                indexes.addAll(columns(other));
            });
            addOwned(entity, entity, "", fields, source, tables);
            String name = entity.table != null ? entity.table : simple(entity.type);
            tables.add(new DataEntity(simple(entity.type), name, "table", fields, key(entity), "Entity Framework Entity: " + simple(entity.type),
                List.copyOf(indexes), source));
        }
        return tables;
    }

    private void addOwned(Entity owner, Entity entity, String prefix, List<DataEntity.Field> fields, String source, List<DataEntity> tables) {
        for (Entity owned : entity.owned) {
            List<DataEntity.Field> own = owned.fields.entrySet().stream().filter(field -> !owned.primaryKey.contains(field.getKey()) || owned.isList)
                .map(field -> {
                    DataEntity.Field value = field.getValue();
                    boolean isDefault = !owned.isJson && !owned.isList && value.name().equals(field.getKey());
                    return new DataEntity.Field(isDefault ? prefix + owned.navigation + "_" + value.name() : value.name(), value.dataType(), value.nullable(), null);
                }).toList();
            if (owned.isJson) {
                fields.add(new DataEntity.Field(owned.navigation, owned.isList ? "json[]" : "json", true, null, own));
            } else if (owned.table == null || owned.table.equals(owner.table)) {
                fields.addAll(own);
                addOwned(owner, owned, prefix + owned.navigation + "_", fields, source, tables);
            } else {
                String id = simple(owned.type).equals(simple(owner.type)) ? owned.table : simple(owned.type);
                tables.add(new DataEntity(id, owned.table, "table", own, key(owned), "Part of " + simple(owner.type), columns(owned), source));
            }
        }
    }

    private static List<DataEntity.Index> columns(Entity entity) {
        return entity.indexes.stream().filter(index -> !index.fields().isEmpty())
            .map(index -> new DataEntity.Index(index.fields().stream().map(name -> entity.columns.getOrDefault(name, name)).toList(), index.unique())).distinct().toList();
    }

    private static String key(Entity entity) {
        return entity.primaryKey.isEmpty() ? null : String.join(", ", entity.primaryKey.stream().map(name -> entity.columns.getOrDefault(name, name)).toList());
    }

    /**
     * Returns the foreign keys.
     *
     * @param technology technology of the relationships
     * @return one relationship for each key, between the IDs of {@link #tables(String)}
     */
    List<Relationship> relationships(String technology) {
        List<Relationship> relationships = new ArrayList<>();
        entities.values().forEach(entity -> {
            Entity source = root(entity);
            entity.keys.stream().filter(key -> entities.containsKey(key.target())).forEach(key -> relationships.add(relationship(simple(source.type), entity, key, technology)));
            entity.owned.stream().filter(owned -> owned.table != null && !owned.isJson && !owned.table.equals(source.table)).forEach(owned ->
                relationships.add(new Relationship(simple(owned.type), simple(source.type), RelationshipType.DEPENDS_ON,
                    "Foreign key: " + simple(owned.type) + "." + simple(source.type) + "Id -> " + simple(source.type), technology)));
        });
        return relationships.stream().distinct().toList();
    }

    private Relationship relationship(String source, Entity entity, Key key, String technology) {
        String target = simple(root(entities.get(key.target())).type);
        String columns = String.join(", ", key.fields().stream().map(name -> entity.columns.getOrDefault(name, name)).toList());
        return new Relationship(source, target, RelationshipType.DEPENDS_ON, "Foreign key: " + source + "." + columns + " -> " + target, technology);
    }
}
