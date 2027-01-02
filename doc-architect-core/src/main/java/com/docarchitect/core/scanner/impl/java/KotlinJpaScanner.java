package com.docarchitect.core.scanner.impl.java;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractScanner;
import com.docarchitect.core.scanner.base.JvmAnnotations;
import com.docarchitect.core.scanner.base.JvmAnnotations.Annotation;
import com.docarchitect.core.scanner.base.JvmAnnotations.Property;
import com.docarchitect.core.scanner.base.JvmAnnotations.Type;
import com.docarchitect.core.util.Technologies;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds JPA entities in Kotlin.
 *
 * <p>Names that the code doesn't give are those that Spring Boot uses: {@code UserAccount} is in the table {@code user_account}, and
 * {@code val owner: User} in the column {@code owner_id}. Only the side of a relationship with the key counts. A many-to-many
 * relationship and an {@code @ElementCollection} have a table of their own.</p>
 *
 * @see JpaEntityScanner
 */
public class KotlinJpaScanner extends AbstractScanner {

    private static final String KOTLIN_FILES = "**/*.kt";
    private static final String TECHNOLOGY = "JPA";
    private static final String TABLE = "table";
    private static final String NAME = "name";
    private static final String KEY_TYPE = "Long";
    private static final Pattern PARAMETER = Pattern.compile("<(?:.*[,\\s])?([\\w.]+)\\??>");
    private static final String[] RELATIONS = {"ManyToOne", "OneToOne", "OneToMany", "ManyToMany"};

    @Override
    public String getId() {
        return "kotlin-jpa";
    }

    @Override
    public String getDisplayName() {
        return "Kotlin JPA Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.KOTLIN);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of(KOTLIN_FILES);
    }

    @Override
    public int getPriority() {
        return 60;
    }

    @Override
    public boolean appliesTo(ScanContext context) {
        return hasAnyFiles(context, KOTLIN_FILES);
    }

    @Override
    public ScanResult scan(ScanContext context) {
        List<Type> types = new ArrayList<>();
        Map<Type, Path> files = new IdentityHashMap<>();
        for (Path file : context.findFiles(KOTLIN_FILES).sorted().toList()) {
            try {
                String content = readFileContent(file);
                if (content.contains(".persistence.")) {
                    for (Type type : JvmAnnotations.read(content)) {
                        types.add(type);
                        files.put(type, file);
                    }
                }
            } catch (IOException e) {
                log.debug("Failed to read {}: {}", file, e.getMessage());
            }
        }
        Entities entities = new Entities(types);
        for (Type type : types) {
            if (Entities.isEntity(type)) {
                int before = entities.tables.size();
                entities.read(type);
                addSource(context, files.get(type), entities.tables, before);
            }
        }
        log.info("Found {} JPA entities in Kotlin", entities.tables.size());
        return buildSuccessResult(List.of(), List.of(), List.of(), List.of(), entities.tables, entities.relationships.stream().distinct().toList(), List.of());
    }

    /** All mapped classes of a project, to follow base classes from file to file. */
    private static final class Entities {

        private final Map<String, Type> byName = new HashMap<>();
        private final List<DataEntity> tables = new ArrayList<>();
        private final List<Relationship> relationships = new ArrayList<>();

        private Entities(List<Type> types) {
            types.forEach(type -> byName.putIfAbsent(type.name(), type));
        }

        private static boolean isEntity(Type type) {
            return type.annotation("Entity").isPresent();
        }

        private void read(Type type) {
            Type owner = owner(type);
            Map<String, DataEntity.Field> fields = new LinkedHashMap<>();
            List<String> keys = new ArrayList<>();
            properties(type, new HashSet<>()).forEach(property -> read(owner, property, false, fields, keys));
            if (owner == type) {
                tables.add(new DataEntity(type.qualifiedName(), tableName(type), TABLE, List.copyOf(fields.values()),
                    keys.isEmpty() ? null : String.join(", ", keys), "JPA Entity: " + type.name()));
            }
        }

        private void read(Type owner, Property property, boolean isKey, Map<String, DataEntity.Field> fields, List<String> keys) {
            if (property.annotation("Transient").isPresent() || property.annotation("Formula").isPresent()) {
                return;
            }
            boolean inKey = isKey || property.annotation("Id", "EmbeddedId").isPresent();
            String type = simpleName(property.type());
            Type part = byName.get(type);
            Optional<Annotation> relation = property.annotation(RELATIONS);
            String column = null;
            if (relation.isPresent()) {
                column = relation(owner, property, relation.get(), fields);
            } else if (property.annotation("ElementCollection").isPresent()) {
                String name = member(property, "CollectionTable", NAME).orElse(tableName(owner) + "_" + snake(property.name()));
                addTable(name, owner, List.of(new DataEntity.Field(snake(owner.name()) + "_id", KEY_TYPE, false, null),
                    new DataEntity.Field(member(property, "Column", NAME).orElse(snake(property.name())), element(property), true, null)), property);
            } else if (part != null && part.annotation("Embeddable").isPresent()) {
                properties(part, new HashSet<>()).forEach(inner -> read(owner, inner, inKey, fields, keys));
            } else {
                column = member(property, "Column", NAME).orElse(snake(property.name()));
                boolean isNullable = property.type() != null && property.type().endsWith("?");
                fields.putIfAbsent(column, new DataEntity.Field(column, type.isEmpty() ? "unknown" : type, isNullable, null));
            }
            if (inKey && column != null) {
                keys.add(column);
            }
        }

        /** Returns the entity whose table has a class: by default all classes that extend an entity are in one table. */
        private Type owner(Type type) {
            return type.supertypes().stream().map(byName::get).filter(parent -> parent != null && parent != type && isEntity(parent)).findFirst()
                .filter(parent -> parent.annotation("Inheritance").flatMap(kind -> kind.source("value", "strategy"))
                    .filter(kind -> !kind.contains("SINGLE_TABLE")).isEmpty())
                .map(this::owner).orElse(type);
        }

        /** Returns the properties of a class, and those of base classes without a table. */
        private List<Property> properties(Type type, Set<String> seen) {
            Map<String, Property> properties = new LinkedHashMap<>();
            if (seen.add(type.name())) {
                type.supertypes().stream().map(byName::get)
                    .filter(parent -> parent != null && parent.annotation("MappedSuperclass").isPresent())
                    .forEach(parent -> properties(parent, seen).forEach(property -> properties.put(property.name(), property)));
                type.properties().forEach(property -> properties.merge(property.name(), property,
                    (inherited, own) -> own.annotations().isEmpty() ? inherited : own));
            }
            return List.copyOf(properties.values());
        }

        /** Reads a relationship, and returns the column with the key if it is in the table of this entity. */
        private String relation(Type owner, Property property, Annotation relation, Map<String, DataEntity.Field> fields) {
            if (relation.source("mappedBy").isPresent()) {
                return null; // The other entity has the key
            }
            boolean toMany = relation.name().endsWith("ToMany");
            String target = relation.source("targetEntity").map(source -> source.replaceFirst("::class.*", "")).map(Entities::simpleName)
                .orElse(toMany ? element(property) : simpleName(property.type()));
            Type known = byName.get(target);
            String id = known == null ? target : owner(known).qualifiedName();
            if (target.isEmpty()) {
                return null;
            }
            Optional<String> key = member(property, "JoinColumn", NAME);
            if (!toMany) {
                String column = key.orElse(snake(property.name()) + "_id");
                add(owner.qualifiedName(), id, owner.name() + "." + column + " -> " + target);
                fields.putIfAbsent(column, new DataEntity.Field(column, KEY_TYPE, property.type() != null && property.type().endsWith("?"), null));
                return column;
            }
            if (relation.name().equals("OneToMany") && property.annotation("JoinColumn").isPresent()) {
                add(id, owner.qualifiedName(), target + "." + key.orElse(snake(property.name()) + "_id") + " -> " + owner.name());
                return null;
            }
            String table = property.annotation("JoinTable").flatMap(join -> join.source(NAME)).map(name -> name.replace("\"", ""))
                .orElse(tableName(owner) + "_" + snake(property.name()));
            addTable(table, owner, List.of(new DataEntity.Field(snake(owner.name()) + "_id", KEY_TYPE, false, null),
                new DataEntity.Field(snake(property.name()) + "_id", KEY_TYPE, false, null)), property);
            add(table, id, table + "." + snake(property.name()) + "_id -> " + target);
            return null;
        }

        private void addTable(String name, Type owner, List<DataEntity.Field> fields, Property property) {
            tables.add(new DataEntity(name, name, TABLE, fields, null, "JPA table for " + owner.name() + "." + property.name()));
            add(name, owner.qualifiedName(), name + "." + fields.getFirst().name() + " -> " + owner.name());
        }

        private void add(String source, String target, String key) {
            relationships.add(new Relationship(source, target, RelationshipType.DEPENDS_ON, "Foreign key: " + key, TECHNOLOGY));
        }

        private static Optional<String> member(Property property, String annotation, String member) {
            return property.annotation(annotation).flatMap(found -> found.texts(member).stream().findFirst())
                .map(name -> name.replaceAll("[`\\\\]", ""));
        }

        private static String tableName(Type type) {
            return type.annotation("Table").flatMap(table -> table.texts(NAME).stream().findFirst())
                .map(name -> name.replaceAll("[`\\\\]", "")).orElse(snake(type.name()));
        }

        /** Returns the type of the elements of a collection. */
        private static String element(Property property) {
            Matcher parameter = PARAMETER.matcher(property.type() == null ? "" : property.type());
            return parameter.find() ? simpleName(parameter.group(1)) : "";
        }

        private static String simpleName(String type) {
            return type == null ? "" : type.replaceAll("<.*|\\?", "").replaceFirst("^.*\\.", "");
        }

        private static String snake(String name) {
            return name.replaceAll("(?<=[a-z0-9])(?=[A-Z])", "_").toLowerCase(Locale.ROOT);
        }
    }
}
