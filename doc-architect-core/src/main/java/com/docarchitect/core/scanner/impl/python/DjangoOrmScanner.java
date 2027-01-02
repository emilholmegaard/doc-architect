package com.docarchitect.core.scanner.impl.python;

import java.util.LinkedHashSet;
import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.base.AbstractPackageDependencyScanner;
import com.docarchitect.core.scanner.base.AbstractScanner;
import com.docarchitect.core.scanner.base.SourceText;
import com.docarchitect.core.scanner.impl.python.PythonClasses.Assignment;
import com.docarchitect.core.scanner.impl.python.PythonClasses.PythonClass;
import com.docarchitect.core.util.Technologies;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Scanner for the tables of Django models.
 *
 * <p>Reads all model files before it decides what is a table, because models often get their fields and even their
 * {@code models.Model} from a base class in another file:
 *
 * <pre>{@code
 * class Order(ModelWithMetadata):
 *     user = models.ForeignKey(settings.AUTH_USER_MODEL, null=True, on_delete=models.SET_NULL)
 *     shop = models.ForeignKey("shop.Shop", on_delete=models.CASCADE)
 *
 *     class Meta:
 *         db_table = "orders"
 * }</pre>
 *
 * <p>Abstract and proxy models aren't tables. A foreign key becomes a column and a relationship. Many-to-many fields are
 * only relationships, because they are stored in a table of their own.
 *
 * @see PythonClasses
 * @see DataEntity
 * @since 1.0.0
 */
public class DjangoOrmScanner extends AbstractScanner {

    private static final String PATTERN_MODELS_PY = "**/models.py";
    private static final String PATTERN_MODELS_SUFFIX = "**/*_models.py";
    private static final String PATTERN_MODELS_PACKAGE = "**/models/**/*.py";
    private static final String DEFAULT_PRIMARY_KEY = "id";

    private static final Set<String> MODEL = Set.of("models.Model", "Model");
    /** Base classes of libraries that are models themselves. Pydantic also has a {@code BaseModel}, which isn't one. */
    private static final Pattern LIBRARY_MODEL = Pattern.compile("(?!BaseModel$)\\w+Model|Abstract(?:Base)?User|AbstractBaseSession|PolymorphicMPTTModel");
    private static final Pattern USER_BASE = Pattern.compile("Abstract(?:Base)?User");
    private static final Pattern FIELD = Pattern.compile("^(?:\\w+\\.)*(\\w+Field|\\w*ForeignKey|ParentalKey)\\s*(?:\\[[^(]*\\]\\s*)?(\\()");
    private static final Pattern NULLABLE = Pattern.compile("\\bnull\\s*=\\s*True");
    private static final Pattern PRIMARY = Pattern.compile("\\bprimary_key\\s*=\\s*True");
    private static final Pattern UNIQUE = Pattern.compile("\\bunique\\s*=\\s*True");
    private static final Pattern INDEXED = Pattern.compile("\\bdb_index\\s*=\\s*True");
    private static final Pattern GROUP = Pattern.compile("\\bfields\\s*=\\s*([(\\[][^)\\]]*)");
    private static final Pattern NAMES = Pattern.compile("[\"']-?(\\w+)[\"']");
    private static final Pattern NOT_DJANGO = Pattern.compile("from sqlalchemy[. ]|declarative_base\\(\\)|from sqlmodel import");

    private static final Map<String, String> SQL_TYPES = Map.ofEntries(
        Map.entry("CharField", "VARCHAR"), Map.entry("TextField", "VARCHAR"), Map.entry("EmailField", "VARCHAR"),
        Map.entry("URLField", "VARCHAR"), Map.entry("SlugField", "VARCHAR"), Map.entry("IntegerField", "INTEGER"),
        Map.entry("SmallIntegerField", "INTEGER"), Map.entry("PositiveIntegerField", "INTEGER"),
        Map.entry("PositiveSmallIntegerField", "INTEGER"), Map.entry("BigIntegerField", "BIGINT"),
        Map.entry("PositiveBigIntegerField", "BIGINT"), Map.entry("BooleanField", "BOOLEAN"),
        Map.entry("DateTimeField", "DATETIME"), Map.entry("DateField", "DATE"), Map.entry("TimeField", "TIME"),
        Map.entry("DecimalField", "DECIMAL"), Map.entry("FloatField", "FLOAT"), Map.entry("BinaryField", "BLOB"),
        Map.entry("JSONField", "JSON"), Map.entry("UUIDField", "UUID"), Map.entry("AutoField", "SERIAL"),
        Map.entry("BigAutoField", "SERIAL"));

    @Override
    public String getId() {
        return "django-orm";
    }

    @Override
    public String getDisplayName() {
        return "Django ORM Scanner";
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.PYTHON);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of(PATTERN_MODELS_PY, PATTERN_MODELS_SUFFIX, PATTERN_MODELS_PACKAGE);
    }

    @Override
    public int getPriority() {
        return 61;
    }

    @Override
    public boolean appliesTo(ScanContext context) {
        return hasAnyFiles(context, PATTERN_MODELS_PY, PATTERN_MODELS_SUFFIX, PATTERN_MODELS_PACKAGE);
    }

    @Override
    public ScanResult scan(ScanContext context) {
        List<PythonClass> classes = new ArrayList<>();
        Map<PythonClass, String> sources = new IdentityHashMap<>();
        Set<String> read = new HashSet<>();
        List<Path> files = Stream.of(PATTERN_MODELS_PY, PATTERN_MODELS_SUFFIX, PATTERN_MODELS_PACKAGE)
            .flatMap(context::findFiles).distinct().sorted().toList();
        boolean usesDjango = false;
        for (Path file : files) {
            try {
                String content = readFileContent(file);
                if (!NOT_DJANGO.matcher(content).find()) {
                    usesDjango |= content.contains("django.db") || content.contains("models.Model");
                    for (PythonClass type : PythonClasses.read(content)) {
                        classes.add(type);
                        sources.put(type, AbstractPackageDependencyScanner.relativePath(context, file));
                    }
                    read.add(PythonModules.moduleName(context.rootPath(), file));
                }
            } catch (IOException e) {
                log.warn("Failed to read {}: {}", file, e.getMessage());
            }
        }
        if (!usesDjango) {
            return emptyResult();
        }
        addBaseClasses(classes, read, PythonModules.of(context.rootPath(), context.findFiles("**/*.py").toList()));
        return new Models(classes, sources).result();
    }

    /** Adds the base classes in other files than those with models, such as {@code mixins.py}. They can have fields too. */
    private static void addBaseClasses(List<PythonClass> classes, Set<String> read, PythonModules modules) {
        Deque<String> todo = new ArrayDeque<>(new TreeSet<>(read));
        while (!todo.isEmpty()) {
            String module = todo.pop();
            for (PythonClass type : modules.types(module)) {
                for (String base : type.bases()) {
                    String origin = base.matches("[\\w.]+") ? modules.resolve(module, base).module() : module;
                    if (modules.contains(origin) && read.add(origin)) {
                        classes.addAll(modules.types(origin));
                        todo.push(origin);
                    }
                }
            }
        }
    }

    /** All models of a project, to follow base classes from file to file. */
    private final class Models {

        private final List<PythonClass> classes;
        private final Map<PythonClass, String> sources;
        private final Map<String, PythonClass> byName = new HashMap<>();
        private final List<DataEntity> entities = new ArrayList<>();
        private final List<Relationship> relationships = new ArrayList<>();

        private Models(List<PythonClass> classes, Map<PythonClass, String> sources) {
            this.classes = classes;
            this.sources = sources;
            classes.forEach(type -> byName.putIfAbsent(type.name(), type));
        }

        private ScanResult result() {
            classes.stream().filter(type -> isModel(type, new HashSet<>()) && !isOption(type, "abstract") && !isOption(type, "proxy"))
                .filter(type -> extendsDjango(type, new HashSet<>()) || hasFields(type))
                .forEach(this::read);
            log.info("Found {} Django models and {} relationships", entities.size(), relationships.size());
            return buildSuccessResult(List.of(), List.of(), List.of(), List.of(), entities, relationships, List.of());
        }

        private boolean isModel(PythonClass type, Set<String> seen) {
            return seen.add(type.name()) && type.bases().stream().anyMatch(base -> {
                PythonClass known = MODEL.contains(base) ? null : byName.get(lastPart(base));
                return known == null ? MODEL.contains(base) || LIBRARY_MODEL.matcher(lastPart(base)).matches() : isModel(known, seen);
            });
        }

        private boolean extendsDjango(PythonClass type, Set<String> seen) {
            return seen.add(type.name()) && type.bases().stream().anyMatch(base -> MODEL.contains(base)
                || byName.containsKey(lastPart(base)) && extendsDjango(byName.get(lastPart(base)), seen));
        }

        /** Base classes of other libraries can also end with "Model", but their fields aren't those of Django. */
        private boolean hasFields(PythonClass type) {
            return assignments(type, new HashSet<>()).stream().anyMatch(assignment -> FIELD.matcher(assignment.value()).find());
        }

        private void read(PythonClass type) {
            Map<String, DataEntity.Field> fields = new LinkedHashMap<>();
            Set<DataEntity.Index> indexes = new LinkedHashSet<>();
            String primaryKey = null;
            for (Assignment assignment : assignments(type, new HashSet<>())) {
                Matcher field = FIELD.matcher(assignment.value());
                if (!field.find() || field.group(1).equals("GenericForeignKey")) {
                    continue;
                }
                String kind = field.group(1);
                String column = assignment.name();
                List<String> arguments = SourceText.arguments(assignment.value(), field.start(2));
                boolean toMany = kind.endsWith("ManyToManyField");
                if (toMany && assignment.value().matches("(?s).*\\bthrough\\s*=.*")) {
                    continue; // The model in between has both keys
                }
                if (toMany || kind.endsWith("Key") || kind.endsWith("OneToOneField")) {
                    column = column + "_id";
                    String description = (toMany ? "Many to many: " + type.name() + "." + assignment.name()
                        : "Foreign key: " + type.name() + "." + column) + " -> ";
                    target(type, arguments).ifPresent(target -> relationships.add(new Relationship(type.name(), target,
                        RelationshipType.DEPENDS_ON, description + target, "Django")));
                }
                if (toMany) {
                    continue;
                }
                fields.putIfAbsent(column, new DataEntity.Field(column, SQL_TYPES.getOrDefault(kind, kind),
                    NULLABLE.matcher(assignment.value()).find(), null));
                if (UNIQUE.matcher(assignment.value()).find()) {
                    indexes.add(new DataEntity.Index(List.of(column), true));
                } else if (INDEXED.matcher(assignment.value()).find() || kind.equals("ForeignKey")) {
                    indexes.add(new DataEntity.Index(List.of(column), false)); // Django adds one for each foreign key
                }
                if (PRIMARY.matcher(assignment.value()).find() && primaryKey == null) {
                    primaryKey = column;
                }
            }
            List<DataEntity.Field> columns = new ArrayList<>(fields.values());
            Optional<PythonClass> parent = parent(type);
            if (primaryKey == null) {
                // Django adds a key, or uses the one of the model that this one extends
                primaryKey = parent.map(p -> tableName(p).replace("_", "") + "_ptr_id").orElse(DEFAULT_PRIMARY_KEY);
                columns.addFirst(new DataEntity.Field(primaryKey, "AutoField", false, null));
            }
            addIndexes(type, fields, indexes);
            String key = primaryKey;
            parent.ifPresent(p -> relationships.add(new Relationship(type.name(), p.name(), RelationshipType.DEPENDS_ON,
                "Foreign key: " + type.name() + "." + key + " -> " + p.name(), "Django")));
            entities.add(new DataEntity(type.name(), tableName(type), "table", columns, primaryKey, "Django Model: " + type.name(),
                List.copyOf(indexes), sources.get(type)));
        }

        /** Returns the model that a model extends, if that one has a table too. */
        private Optional<PythonClass> parent(PythonClass type) {
            return type.bases().stream().filter(base -> !MODEL.contains(base)).map(base -> byName.get(lastPart(base)))
                .filter(known -> known != null && known != type && isModel(known, new HashSet<>()) && !isOption(known, "abstract")).findFirst();
        }

        /** Returns the fields of a class and of the base classes without a table. */
        private List<Assignment> assignments(PythonClass type, Set<String> seen) {
            List<Assignment> result = new ArrayList<>(type.assignments());
            for (String base : type.bases()) {
                PythonClass known = MODEL.contains(base) ? null : byName.get(lastPart(base));
                if (known != null && seen.add(known.name()) && (isOption(known, "abstract") || !isModel(known, new HashSet<>()))) {
                    Set<String> own = new HashSet<>(result.stream().map(Assignment::name).toList());
                    assignments(known, seen).stream().filter(inherited -> !own.contains(inherited.name())).forEach(result::add);
                }
            }
            return result;
        }

        private Optional<String> target(PythonClass type, List<String> arguments) {
            return arguments.stream().filter(argument -> argument.matches("(?s)to\\s*=.*")).findFirst()
                .map(argument -> argument.replaceFirst("to\\s*=\\s*", ""))
                .or(() -> arguments.stream().findFirst().filter(argument -> !argument.matches("(?s)\\w+\\s*=.*")))
                .flatMap(argument -> {
                    String name = lastPart(SourceText.literal(argument).orElse(argument));
                    if (name.equals("self")) {
                        return Optional.of(type.name());
                    }
                    return name.equals("AUTH_USER_MODEL") || name.startsWith("get_user_model") ? user() : Optional.of(name);
                })
                .filter(name -> name.matches("\\w+")).map(this::spelled);
        }

        /** Returns the name of a model as its class has it. Django ignores the case in texts such as "shop.order". */
        private String spelled(String name) {
            return byName.containsKey(name) ? name
                : classes.stream().map(PythonClass::name).filter(name::equalsIgnoreCase).findFirst().orElse(name);
        }

        /** Returns the class of the users, which code only refers to by a setting. */
        private Optional<String> user() {
            return classes.stream().filter(type -> !isOption(type, "abstract")
                && type.bases().stream().anyMatch(base -> USER_BASE.matcher(lastPart(base)).matches())).map(PythonClass::name).findFirst();
        }

        /** Reads the indexes in Meta. They name fields, and those of relations have another name in the database. */
        private void addIndexes(PythonClass type, Map<String, DataEntity.Field> fields, Set<DataEntity.Index> indexes) {
            option(type, "indexes").ifPresent(list -> GROUP.matcher(list).results().forEach(index -> indexes.add(index(index.group(1), false, fields))));
            option(type, "constraints").ifPresent(list -> Pattern.compile("(?=\\b\\w+Constraint\\s*\\()").splitAsStream(list).filter(part -> part.startsWith("UniqueConstraint"))
                .forEach(part -> GROUP.matcher(part).results().forEach(index -> indexes.add(index(index.group(1), true, fields)))));
            option(type, "unique_together").ifPresent(list -> {
                String groups = list.matches("(?s)[(\\[]\\s*[(\\[].*") ? list.substring(1) : list;
                Pattern.compile("[(\\[]([^)\\]]*)").matcher(groups).results().forEach(index -> indexes.add(index(index.group(1), true, fields)));
            });
            indexes.removeIf(index -> index.fields().isEmpty());
        }

        private static DataEntity.Index index(String text, boolean unique, Map<String, DataEntity.Field> fields) {
            return new DataEntity.Index(NAMES.matcher(text).results().map(name -> name.group(1))
                .map(name -> fields.containsKey(name + "_id") ? name + "_id" : name).toList(), unique);
        }

        private boolean isOption(PythonClass type, String name) {
            return option(type, name).filter("True"::equals).isPresent();
        }

        private Optional<String> option(PythonClass type, String name) {
            return type.inner().stream().filter(inner -> inner.name().equals("Meta")).flatMap(meta -> meta.assignments().stream())
                .filter(assignment -> assignment.name().equals(name)).map(Assignment::value).findFirst();
        }

        private String tableName(PythonClass type) {
            return option(type, "db_table").flatMap(SourceText::literal)
                .orElseGet(() -> type.name().replaceAll("([a-z])([A-Z])", "$1_$2").toLowerCase());
        }
    }

    private static String lastPart(String name) {
        return name.substring(name.lastIndexOf('.') + 1);
    }
}
