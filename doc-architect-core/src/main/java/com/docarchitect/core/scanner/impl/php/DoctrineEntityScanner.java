package com.docarchitect.core.scanner.impl.php;

import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;
import com.docarchitect.core.scanner.ApplicabilityStrategies;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScannerApplicabilityStrategy;
import com.docarchitect.core.scanner.base.AbstractPackageDependencyScanner;
import com.docarchitect.core.scanner.base.AbstractScanner;
import com.docarchitect.core.scanner.base.SourceText;
import com.docarchitect.core.scanner.impl.php.PhpClasses.Annotation;
import com.docarchitect.core.scanner.impl.php.PhpClasses.Member;
import com.docarchitect.core.scanner.impl.php.PhpClasses.PhpClass;
import com.docarchitect.core.util.Technologies;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Scanner for Doctrine ORM entity declarations in PHP source files.
 *
 * <p>Parses Doctrine entity definitions to extract database entities, fields,
 * and relationships. Supports both PHP 8 attributes and legacy Doctrine annotations.
 *
 * <p><b>Supported Entity Detection - PHP 8 Attributes</b></p>
 * <ul>
 *   <li>{@code #[Entity]} - Entity marker</li>
 *   <li>{@code #[Table(name: 'users')]} - Custom table name</li>
 *   <li>{@code #[Column(type: 'string', length: 255)]} - Column definition</li>
 *   <li>{@code #[Id]} - Primary key marker</li>
 *   <li>{@code #[GeneratedValue]} - Auto-increment</li>
 * </ul>
 *
 * <p><b>Supported Entity Detection - Doctrine Annotations</b></p>
 * <ul>
 *   <li>{@code @Entity} - Entity marker</li>
 *   <li>{@code @Table(name="users")} - Custom table name</li>
 *   <li>{@code @Column(type="string")} - Column definition</li>
 *   <li>{@code @Id} - Primary key marker</li>
 * </ul>
 *
 * <p><b>Relationship Detection</b></p>
 * <ul>
 *   <li>{@code #[OneToMany(targetEntity: Post::class)]} - One-to-many</li>
 *   <li>{@code #[ManyToOne(targetEntity: User::class)]} - Many-to-one</li>
 *   <li>{@code #[OneToOne(targetEntity: Profile::class)]} - One-to-one</li>
 *   <li>{@code #[ManyToMany(targetEntity: Tag::class)]} - Many-to-many</li>
 *   <li>{@code @OneToMany(targetEntity="Post")} - Legacy annotation style</li>
 * </ul>
 *
 * <p>Columns and keys can also be in traits and in mapped superclasses. Of a relationship with two sides, only the side with the
 * key counts if the other entity is in the project. A many-to-many relationship becomes a table with two keys.</p>
 *
 * @see DataEntity
 * @see Relationship
 * @since 1.0.0
 */
public class DoctrineEntityScanner extends AbstractScanner {

    private static final String PHP_FILES = "**/*.php";
    private static final Pattern MAPPING = Pattern.compile("#\\[(?:\\w+\\\\)?(?:Entity|Column|MappedSuperclass)\\b|@(?:\\w+\\\\)?(?:Entity|Column|MappedSuperclass)\\b"
        + "|Doctrine\\\\ORM\\\\Mapping");
    private static final Pattern QUOTE = Pattern.compile("['\"]");
    private static final String TECHNOLOGY = "Doctrine";
    private static final String TABLE = "table";
    private static final String DEFAULT_KEY = "id";
    private static final String DEFAULT_KEY_TYPE = "integer";
    private static final String[] RELATIONS = {"ManyToOne", "OneToOne", "OneToMany", "ManyToMany"};

    @Override
    public String getId() {
        return "doctrine-entities";
    }

    @Override
    public String getDisplayName() {
        return "Doctrine Entity Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.PHP);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of(PHP_FILES);
    }

    @Override
    public int getPriority() {
        return 60;
    }

    @Override
    public ScannerApplicabilityStrategy getApplicabilityStrategy() {
        return ApplicabilityStrategies.hasPhpFiles()
            .and(ApplicabilityStrategies.hasDoctrine()
                .or(ApplicabilityStrategies.hasFileContaining("#[Entity]", "@Entity", "Doctrine\\ORM\\Mapping", "ORM\\Entity")));
    }

    @Override
    public ScanResult scan(ScanContext context) {
        Map<String, PhpClass> classes = new LinkedHashMap<>();
        Map<String, Path> files = new HashMap<>();
        for (Path file : context.findFiles(PHP_FILES).sorted().toList()) {
            try {
                String content = readFileContent(file);
                if (MAPPING.matcher(content).find()) {
                    PhpClasses.read(content).forEach(type -> {
                        classes.putIfAbsent(type.fullName(), type);
                        files.putIfAbsent(type.fullName(), file);
                    });
                }
            } catch (IOException | RuntimeException e) {
                log.warn("Failed to read Doctrine entity: {} - {}", file, e.toString());
            }
        }
        Mapping mapping = new Mapping(classes);
        for (PhpClass type : classes.values()) {
            if (Mapping.isEntity(type)) {
                mapping.read(type);
                String path = AbstractPackageDependencyScanner.relativePath(context, files.get(type.fullName()));
                mapping.entities.replaceAll((name, entity) -> entity.source() == null ? entity.withSource(path) : entity);
            }
        }
        log.info("Found {} Doctrine entities and {} relationships", mapping.entities.size(), mapping.relationships.size());
        return buildSuccessResult(List.of(), List.of(), List.of(), List.of(), List.copyOf(mapping.entities.values()), mapping.relationships, List.of());
    }

    /** All mapped classes of a project, to follow traits and base classes from file to file. */
    private static final class Mapping {

        private final Map<String, PhpClass> classes;
        private final Map<String, DataEntity> entities = new LinkedHashMap<>();
        private final List<Relationship> relationships = new ArrayList<>();

        private Mapping(Map<String, PhpClass> classes) {
            this.classes = classes;
        }

        private static boolean isEntity(PhpClass type) {
            return type.annotation("Entity").isPresent();
        }

        private void read(PhpClass type) {
            PhpClass owner = owner(type);
            Map<String, DataEntity.Field> fields = new LinkedHashMap<>();
            String key = null;
            for (Member member : members(type, new HashSet<>())) {
                Optional<Annotation> column = member.annotation("Column");
                Optional<Annotation> relation = member.annotation(RELATIONS);
                String name = null;
                if (relation.isPresent()) {
                    name = relation(owner, member, relation.get(), fields);
                } else if (column.isPresent()) {
                    name = column.get().text("name").orElse(member.name());
                    fields.putIfAbsent(name, new DataEntity.Field(name, dataType(member, column.get()), isNullable(member, column.get()), null));
                }
                if (key == null && name != null && member.annotation("Id").isPresent()) {
                    key = name;
                }
            }
            if (owner == type) {
                entities.put(type.fullName(), new DataEntity(type.fullName(), tableName(type), TABLE, List.copyOf(fields.values()),
                    key == null ? DEFAULT_KEY : key, "Doctrine Entity: " + type.name()));
            }
        }

        /** Returns the entity whose table has a class. Classes that extend an entity can all be in one table. */
        private PhpClass owner(PhpClass type) {
            PhpClass current = type;
            Set<String> seen = new HashSet<>();
            while (current.parent() != null && seen.add(current.parent()) && classes.containsKey(current.parent())) {
                current = classes.get(current.parent());
                if (isEntity(current) && current.annotation("InheritanceType").flatMap(kind -> kind.first("value"))
                    .filter(kind -> kind.contains("SINGLE_TABLE")).isPresent()) {
                    return current;
                }
            }
            return type;
        }

        /** Returns the members of a class, and those of its traits and of base classes without a table. */
        private List<Member> members(PhpClass type, Set<String> seen) {
            List<Member> members = new ArrayList<>();
            if (seen.add(type.fullName())) {
                Stream.concat(type.traits().stream(), Stream.ofNullable(type.parent())).map(classes::get).filter(Objects::nonNull)
                    .filter(other -> !isEntity(other)).forEach(other -> members.addAll(members(other, seen)));
                members.addAll(type.members().stream().filter(member -> !member.isMethod()).toList());
            }
            return members;
        }

        /** Reads a relationship, and returns the column with the key if it is in the table of this entity. */
        private String relation(PhpClass owner, Member member, Annotation relation, Map<String, DataEntity.Field> fields) {
            Optional<String> reference = relation.first("targetEntity").or(() -> Optional.ofNullable(member.type()));
            if (reference.isEmpty() || reference.get().endsWith("Collection")) {
                return null;
            }
            String target = target(owner, reference.get());
            boolean isKnown = classes.containsKey(target);
            boolean isInverse = relation.named("mappedBy").isPresent() || relation.name().equals("OneToMany");
            if (isInverse && isKnown) {
                return null; // The other entity has the key
            }
            if (relation.name().equals("ManyToMany") && isKnown) {
                joinTable(owner, member, classes.get(target));
                return null;
            }
            relationships.add(new Relationship(owner.fullName(), isKnown ? owner(classes.get(target)).fullName() : target,
                RelationshipType.DEPENDS_ON, relation.name() + " to " + target, TECHNOLOGY));
            if (isInverse || relation.name().equals("ManyToMany")) {
                return null;
            }
            Optional<Annotation> join = member.annotation("JoinColumn");
            String column = join.flatMap(value -> value.text("name")).orElse(snake(member.name()) + "_id");
            boolean isNullable = join.flatMap(value -> value.named("nullable")).map(value -> !value.equals("false")).orElse(true);
            fields.putIfAbsent(column, new DataEntity.Field(column, isKnown ? keyType(classes.get(target)) : DEFAULT_KEY_TYPE, isNullable, null));
            return column;
        }

        private void joinTable(PhpClass owner, Member member, PhpClass target) {
            Optional<Annotation> join = member.annotation("JoinTable");
            String name = join.flatMap(table -> table.text("name")).orElse(tableName(owner) + "_" + tableName(target));
            List<String> columns = List.of(
                member.annotation("JoinColumn").flatMap(column -> column.text("name")).orElse(snake(owner.name()) + "_id"),
                member.annotation("InverseJoinColumn").flatMap(column -> column.text("name")).orElse(snake(target.name()) + "_id"));
            if (entities.putIfAbsent(name, new DataEntity(name, name, TABLE, List.of(
                new DataEntity.Field(columns.get(0), keyType(owner), false, null),
                new DataEntity.Field(columns.get(1), keyType(target), false, null)), String.join(", ", columns),
                "Doctrine join table: " + owner.name() + "." + member.name())) == null) {
                for (PhpClass side : List.of(owner, target)) {
                    relationships.add(new Relationship(name, owner(side).fullName(), RelationshipType.DEPENDS_ON,
                        "ManyToMany: " + owner.name() + "." + member.name(), TECHNOLOGY));
                }
            }
        }

        private static String target(PhpClass type, String reference) {
            // Annotations can have the full name of a class as a text, which has no slash in front of it
            String name = QUOTE.matcher(reference).replaceAll("").replace("\\\\", "\\");
            return !name.equals(reference) && name.contains("\\") ? name.replaceFirst("^\\\\", "") : type.resolve(name);
        }

        private String keyType(PhpClass type) {
            return members(type, new HashSet<>()).stream().filter(member -> member.annotation("Id").isPresent())
                .flatMap(member -> member.annotation("Column").map(column -> dataType(member, column)).stream()).findFirst().orElse(DEFAULT_KEY_TYPE);
        }

        private static String tableName(PhpClass type) {
            return type.annotation("Table").flatMap(table -> table.first("name")).flatMap(SourceText::literal)
                .map(name -> name.replace("`", "")).orElse(snake(type.name()));
        }

        /** Returns the type of a column: a text, or a constant such as {@code Types::INTEGER}. */
        private static String dataType(Member member, Annotation column) {
            return column.named("type").map(type -> SourceText.literal(type)
                    .orElse(type.substring(type.lastIndexOf(':') + 1).toLowerCase(Locale.ROOT)))
                .orElse(member.type() == null ? "mixed" : member.type().replace("?", ""));
        }

        private static boolean isNullable(Member member, Annotation column) {
            return column.named("nullable").map("true"::equals).orElse(member.type() != null && member.type().startsWith("?"));
        }

        private static String snake(String name) {
            return PhpNames.snake(name);
        }
    }
}
