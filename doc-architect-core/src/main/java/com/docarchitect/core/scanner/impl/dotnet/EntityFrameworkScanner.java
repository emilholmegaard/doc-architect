package com.docarchitect.core.scanner.impl.dotnet;

import java.util.stream.Stream;
import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;
import com.docarchitect.core.scanner.ApplicabilityStrategies;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScanStatistics;
import com.docarchitect.core.scanner.ScannerApplicabilityStrategy;
import com.docarchitect.core.scanner.ast.AstParserFactory;
import com.docarchitect.core.scanner.ast.DotNetAst;
import com.docarchitect.core.scanner.base.AbstractAstScanner;
import com.docarchitect.core.scanner.base.AbstractPackageDependencyScanner;
import com.docarchitect.core.scanner.base.SourceText;
import com.docarchitect.core.util.InverseRelationships;
import com.docarchitect.core.scanner.base.FallbackParsingStrategy;
import com.docarchitect.core.util.Technologies;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Scanner for Entity Framework (EF Core) database entities in C# source files.
 *
 * <p>Uses regex patterns to extract DbContext classes, DbSet properties,
 * entity classes, and navigation properties.
 *
 * <p><b>Supported Patterns</b></p>
 *
 * <p><b>DbContext Declaration:</b></p>
 * <pre>{@code
 * public class ApplicationDbContext : DbContext
 * {
 *     public DbSet<User> Users { get; set; }
 *     public DbSet<Post> Posts { get; set; }
 *     public DbSet<Comment> Comments { get; set; }
 * }
 * }</pre>
 *
 * <p><b>Entity Classes:</b></p>
 * <pre>{@code
 * public class User
 * {
 *     public int Id { get; set; }
 *     public string Name { get; set; }
 *     public string Email { get; set; }
 *
 *     // Navigation property (one-to-many)
 *     public ICollection<Post> Posts { get; set; }
 * }
 * }</pre>
 *
 * <p><b>Navigation Properties:</b></p>
 * <ul>
 *   <li>{@code public ICollection<T>} - One-to-many relationship</li>
 *   <li>{@code public List<T>} - One-to-many relationship</li>
 *   <li>{@code public T} - Many-to-one or one-to-one relationship</li>
 * </ul>
 *
 * <p><b>Regex Patterns</b></p>
 * <ul>
 *   <li>DBCONTEXT_PATTERN: Matches DbContext class declarations</li>
 *   <li>DBSET_PATTERN: Matches DbSet property declarations</li>
 *   <li>CLASS_PATTERN: Matches class declarations</li>
 *   <li>PROPERTY_PATTERN: Matches property declarations with getters/setters</li>
 *   <li>COLLECTION_NAV_PATTERN: Matches navigation property collections</li>
 * </ul>
 *
 * @see DataEntity
 * @since 1.0.0
 */
public class EntityFrameworkScanner extends AbstractAstScanner<DotNetAst.CSharpClass> {

    // Scanner identification constants
    private static final String SCANNER_ID = "entity-framework";
    private static final String SCANNER_NAME = "Entity Framework Scanner";
    private static final int SCANNER_PRIORITY = 60;

    public EntityFrameworkScanner() {
        super(AstParserFactory.getDotNetParser());
    }
    
    // File pattern constants
    private static final String DBCONTEXT_FILE_PATTERN = "**/*DbContext.cs";
    private static final String CS_FILE_PATTERN = "**/*.cs";
    
    // Regex pattern strings
    private static final String DBCONTEXT_REGEX =
        "\\bclass\\s+\\w+\\s*(?:\\((?:[^()]|\\([^()]*\\))*\\)\\s*)?:\\s*[\\w.]*DbContext\\b|\\bpartial\\s+class\\s+\\w*Context\\b";
    private static final String DBSET_REGEX =
        "public\\s+(?:(?:virtual|override|required|new)\\s+)*DbSet<(?:\\w+\\.)*(\\w+)>\\??\\s+(\\w+)\\s*(?:\\{[^}]*\\bget\\b|=>)";
    private static final String CLASS_REGEX = "public\\s+class\\s+(\\w+)\\s*(?::\\s*\\w+)?\\s*(?:\\{|$)";
    private static final String PROPERTY_REGEX = "public\\s+(\\w+(?:<[^>]+>)?)\\s+(\\w+)\\s*\\{[^}]*get;[^}]*set;[^}]*\\}";
    private static final String COLLECTION_NAV_REGEX = "public\\s+(?:ICollection|List)<(\\w+)>\\s+(\\w+)\\s*\\{[^}]*get;[^}]*set;[^}]*\\}";
    private static final String SINGLE_NAV_REGEX = "public\\s+(\\w+)\\s+(\\w+)\\s*\\{[^}]*get;[^}]*set;[^}]*\\}";
    
    // Relationship type constants
    private static final String ONE_TO_MANY_DESCRIPTION = "One-to-Many relationship";
    private static final String MANY_TO_ONE_DESCRIPTION = "Many-to-One relationship";
    private static final String RELATIONSHIP_SOURCE = "Entity Framework";
    private static final String ENTITY_TYPE = "table";
    
    // Type name constants
    private static final Pattern COLLECTION_TYPE_PATTERN = Pattern.compile(
        "^(ICollection|IList|List|IEnumerable|IReadOnlyCollection|IReadOnlyList|HashSet|ISet|Collection)<");
    private static final String ICOLLECTION_TYPE = "ICollection<";
    private static final String LIST_TYPE = "List<";
    
    // Regex compile flags
    private static final int REGEX_FLAGS = Pattern.DOTALL;

    /** A column of FluentMigrator with a reference to another class: {@code WithColumn(nameof(Order.UserId)).AsInt32().ForeignKey<User>()}. */
    private static final Pattern MIGRATOR_KEY = Pattern.compile(
        "nameof\\((\\w+)\\.(\\w+)\\)(?:(?!nameof|;).)*?\\.ForeignKey<(\\w+)>", REGEX_FLAGS);

    /** The part of the code that configures an entity. */
    private static final Pattern CONFIGURED_ENTITY = Pattern.compile("(?:\\bIEntityTypeConfiguration|\\.Entity)<(?:\\w+\\.)*(\\w+)>");
    /** A relation in that part: {@code HasOne<Payment>().WithMany()}, or {@code HasMany(buyer => buyer.Payments).WithOne()}. */
    private static final Pattern CONFIGURED_RELATION = Pattern.compile(
        "\\.Has(One|Many)(?:<(?:\\w+\\.)*(\\w+)>)?\\(\\s*(?:\\w+\\s*=>\\s*\\w+\\.(\\w+)|\"(\\w+)\")?\\s*\\)\\s*\\.With(One|Many)\\(");
    private static final Pattern CONFIGURED_INDEX = Pattern.compile("\\.HasIndex\\(((?:[^()]|\\([^()]*\\))*)\\)");
    private static final Pattern MEMBER = Pattern.compile("\\b\\w+\\.(\\w+)");
    private static final Pattern CLASS_INDEX = Pattern.compile("\\[Index\\(((?:[^()]|\\([^()]*\\))*)\\)](?:\\s*\\[[^\\]]*])*\\s*public\\s+(?:\\w+\\s+)*class\\s+(\\w+)");
    private static final Pattern TO_TABLE = Pattern.compile("\\.ToTable\\(\\s*\"([^\"]+)\"");

    /** Messages to other systems can share a base class with entities. */
    private static final Pattern MESSAGE = Pattern.compile("(?:Create|Update|Get|Delete|Add)\\w+(?:Request|Response)");

    /**
     * Regex to match DbContext class: public class AppDbContext : DbContext, or IdentityDbContext and others like it.
     */
    private static final Pattern DBCONTEXT_PATTERN = Pattern.compile(DBCONTEXT_REGEX);

    /**
     * Regex to match DbSet property: public DbSet<User> Users { get; set; }, or with => Set<User>().
     * Captures: (1) entity type, (2) property name.
     */
    private static final Pattern DBSET_PATTERN = Pattern.compile(DBSET_REGEX, REGEX_FLAGS);

    /**
     * Regex to match class declaration: public class User.
     * Captures: (1) class name.
     */
    private static final Pattern CLASS_PATTERN = Pattern.compile(CLASS_REGEX);

    /**
     * Regex to match property: public string Name { get; set; }.
     * Captures: (1) type, (2) name.
     */
    private static final Pattern PROPERTY_PATTERN = Pattern.compile(PROPERTY_REGEX, REGEX_FLAGS);

    /**
     * Regex to match collection navigation property: public ICollection<Post> Posts { get; set; }.
     * Captures: (1) entity type, (2) property name.
     */
    private static final Pattern COLLECTION_NAV_PATTERN = Pattern.compile(COLLECTION_NAV_REGEX, REGEX_FLAGS);

    /**
     * Regex to match single navigation property: public User Author { get; set; }.
     * Captures: (1) type, (2) name.
     */
    private static final Pattern SINGLE_NAV_PATTERN = Pattern.compile(SINGLE_NAV_REGEX, REGEX_FLAGS);

    @Override
    public String getId() {
        return SCANNER_ID;
    }

    @Override
    public String getDisplayName() {
        return SCANNER_NAME;
    }

    @Override
    public Set<String> getSupportedLanguages() {
        return Set.of(Technologies.CSHARP, Technologies.DOTNET);
    }

    @Override
    public Set<String> getSupportedFilePatterns() {
        return Set.of(DBCONTEXT_FILE_PATTERN, CS_FILE_PATTERN);
    }

    @Override
    public int getPriority() {
        return SCANNER_PRIORITY;
    }

    @Override
    public ScannerApplicabilityStrategy getApplicabilityStrategy() {
        return ApplicabilityStrategies.hasCSharpFiles()
            .and(ApplicabilityStrategies.hasEntityFramework()
                .or(ApplicabilityStrategies.hasFileContaining("Microsoft.EntityFrameworkCore", "DbContext", "DbSet<")));
    }

    @Override
    public ScanResult scan(ScanContext context) {
        log.info("Scanning Entity Framework entities in: {}", context.rootPath());

        List<DataEntity> dataEntities = new ArrayList<>();
        List<Relationship> relationships = new ArrayList<>();
        Set<String> entityNames = new HashSet<>();
        Map<String, String> tableNames = new HashMap<>();
        Map<String, DotNetAst.CSharpClass> classesByName = new HashMap<>();
        Map<String, String> baseClassMap = new HashMap<>(); // Maps entity name to base class name
        ScanStatistics.Builder statsBuilder = new ScanStatistics.Builder();

        List<Path> csFiles = context.findFiles(CS_FILE_PATTERN).toList();
        statsBuilder.filesDiscovered(csFiles.size());

        if (csFiles.isEmpty()) {
            return emptyResult();
        }

        List<Path> contextFiles = new ArrayList<>();
        Map<String, List<Path>> contextsOfEntity = new HashMap<>();
        Map<String, List<Path>> filesOfClass = new HashMap<>();
        // First pass: Find DbContext and collect entity names from DbSet properties
        for (Path csFile : csFiles) {
            try {
                if (collectEntityNamesFromDbContext(csFile, entityNames, tableNames, contextsOfEntity)) {
                    contextFiles.add(csFile);
                }
            } catch (Exception e) {
                log.warn("Failed to parse DbContext file: {} - {}", csFile, e.getMessage());
            }
        }

        // Other projects in the solution can have classes with the same name, such as for the API
        List<Path> contexts = contextFiles;
        csFiles = csFiles.stream().sorted(Comparator.comparingInt((Path file) ->
            -contexts.stream().mapToInt(contextFile -> closeness(contextFile, file)).max().orElse(0))).toList();

        // Second pass: Find entities from OnModelCreating Fluent API
        for (Path csFile : csFiles) {
            try {
                collectEntityNamesFromFluentApi(csFile, entityNames);
            } catch (Exception e) {
                log.warn("Failed to parse Fluent API in file: {} - {}", csFile, e.getMessage());
            }
        }

        // The name in the configuration goes before the name of the property
        for (Path csFile : csFiles) {
            try {
                collectTableNames(csFile, tableNames);
            } catch (Exception e) {
                log.warn("Failed to read table names in file: {} - {}", csFile, e.getMessage());
            }
        }

        // Third pass: Build inheritance map for all classes (using AST)
        for (Path csFile : csFiles) {
            try {
                buildInheritanceMap(csFile, baseClassMap);
                parseAstFile(csFile).forEach(type -> {
                    classesByName.putIfAbsent(type.name(), type);
                    filesOfClass.computeIfAbsent(type.name(), name -> new ArrayList<>()).add(csFile);
                });
            } catch (Exception e) {
                log.warn("Failed to build inheritance map from file: {} - {}", csFile, e.getMessage());
            }
        }

        addReachableEntities(entityNames, tableNames, classesByName);

        // Fourth pass: Detect entities through inheritance (e.g., classes inheriting from BaseEntity)
        for (Path csFile : csFiles) {
            try {
                collectEntityNamesFromInheritance(csFile, entityNames, baseClassMap);
            } catch (Exception e) {
                log.warn("Failed to detect entities by inheritance in file: {} - {}", csFile, e.getMessage());
            }
        }

        log.debug("Discovered {} potential entity types", entityNames.size());

        // Final pass: Parse entity classes with three-tier fallback
        for (Path csFile : csFiles) {
            if (!shouldScanFile(csFile)) {
                continue;
            }

            statsBuilder.incrementFilesScanned();

            // Use three-tier parsing with fallback
            FileParseResult<EntityResult> result = parseWithFallback(
                csFile,
                classes -> extractEntitiesFromAST(
                    classes.stream().map(type -> withInheritedProperties(type, classesByName)).toList(), entityNames, tableNames, classesByName),
                createFallbackStrategy(entityNames, tableNames),
                statsBuilder
            );

            if (result.isSuccess()) {
                for (EntityResult entityResult : result.getData()) {
                    String name = entityResult.entity().componentId();
                    if (!isClosest(csFile, contextsOfEntity.get(name), filesOfClass.getOrDefault(name, List.of()))) {
                        continue; // A class with the same name in another application, such as a mobile app
                    }
                    dataEntities.add(entityResult.entity().withSource(AbstractPackageDependencyScanner.relativePath(context, csFile)));
                    relationships.addAll(entityResult.relationships());
                }
            }
        }

        for (Path csFile : csFiles) {
            try {
                String content = readFileContent(csFile);
                addMigratorKeys(content, entityNames, relationships);
                addConfiguredRelations(content, entityNames, filesOfClass, relationships);
                addConfiguredIndexes(content, dataEntities);
            } catch (IOException e) {
                log.warn("Failed to read file: {} - {}", csFile, e.getMessage());
            }
        }

        List<Relationship> keys = new ArrayList<>(keys(relationships, classesByName));
        applySnapshots(context, csFiles, dataEntities, keys);

        ScanStatistics statistics = statsBuilder.build();
        log.info("Found {} Entity Framework entities and {} relationships (success rate: {:.1f}%, overall parse rate: {:.1f}%)",
                dataEntities.size(), relationships.size(), statistics.getSuccessRate(), statistics.getOverallParseRate());

        return buildSuccessResult(
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            dataEntities,
            keys,
            List.of(),
            statistics
        );
    }

    /** The snapshot of a context is what the database has, so it replaces what the classes say. */
    private void applySnapshots(ScanContext context, List<Path> files, List<DataEntity> entities, List<Relationship> keys) {
        Set<String> contexts = new HashSet<>();
        Set<String> taken = new HashSet<>();
        for (Path file : files.stream().filter(path -> path.getFileName().toString().endsWith("ModelSnapshot.cs")).sorted().toList()) {
            try {
                Optional<EntityFrameworkSnapshot> snapshot = EntityFrameworkSnapshot.read(readFileContent(file));
                // Some projects have migrations for each kind of database
                if (snapshot.isEmpty() || !contexts.add(snapshot.get().context())) {
                    continue;
                }
                List<DataEntity> tables = snapshot.get().tables(AbstractPackageDependencyScanner.relativePath(context, file));
                Set<String> names = tables.stream().map(DataEntity::componentId).collect(Collectors.toSet());
                entities.removeIf(entity -> names.contains(entity.componentId()) && !taken.contains(entity.componentId()));
                keys.removeIf(key -> names.contains(key.sourceId()) && !taken.contains(key.sourceId()));
                // Two contexts can store the same class, each in its own database
                tables.forEach(table -> entities.add(!taken.contains(table.componentId()) ? table : new DataEntity(
                    snapshot.get().context() + "." + table.componentId(), table.name(), table.type(), table.fields(), table.primaryKey(),
                    table.description(), table.indexes(), table.source())));
                snapshot.get().relationships(RELATIONSHIP_SOURCE).forEach(key -> keys.add(new Relationship(
                    taken.contains(key.sourceId()) ? snapshot.get().context() + "." + key.sourceId() : key.sourceId(),
                    taken.contains(key.targetId()) ? snapshot.get().context() + "." + key.targetId() : key.targetId(),
                    key.type(), key.description(), key.technology())));
                taken.addAll(names);
            } catch (IOException | RuntimeException e) {
                log.warn("Failed to read snapshot: {} - {}", file, e.toString());
            }
        }
    }

    private static void addMigratorKeys(String content, Set<String> entityNames, List<Relationship> relationships) {
        if (!content.contains(".ForeignKey<")) {
            return;
        }
        Matcher key = MIGRATOR_KEY.matcher(content);
        while (key.find()) {
            if (entityNames.contains(key.group(1)) && entityNames.contains(key.group(3))) {
                relationships.add(new Relationship(key.group(1), key.group(3), RelationshipType.DEPENDS_ON,
                    "Foreign key: " + key.group(1) + "." + key.group(2) + " -> " + key.group(3), RELATIONSHIP_SOURCE));
            }
        }
    }

    /**
     * Internal record to hold entity and its relationships together.
     */
    private record EntityResult(DataEntity entity, List<Relationship> relationships) {}

    /**
     * Extracts entities from parsed AST classes using AST analysis.
     * This is the Tier 1 (HIGH confidence) parsing strategy.
     *
     * @param classes the parsed C# classes
     * @param entityNames set of known entity names
     * @param tableNames table names by entity, if the code has them
     * @return list of entity results (entity + relationships)
     */
    private List<EntityResult> extractEntitiesFromAST(
        List<DotNetAst.CSharpClass> classes, Set<String> entityNames, Map<String, String> tableNames,
        Map<String, DotNetAst.CSharpClass> classesByName
    ) {
        List<EntityResult> results = new ArrayList<>();
        Set<String> processedEntities = new HashSet<>();

        for (DotNetAst.CSharpClass csharpClass : classes) {
            String className = csharpClass.name();

            // Only process if this is a known entity
            if (!entityNames.contains(className)) {
                continue;
            }

            // Skip if already processed (avoid duplicates from multiple files)
            if (processedEntities.contains(className)) {
                continue;
            }
            processedEntities.add(className);

            // Extract properties and detect primary key
            List<DataEntity.Field> fields = extractEntityFieldsFromAst(csharpClass, entityNames, classesByName, 0);
            String primaryKey = findPrimaryKeyFromProperties(csharpClass);

            // Extract relationships
            List<Relationship> relationships = new ArrayList<>();
            extractNavigationRelationshipsFromAst(csharpClass, entityNames, relationships);

            // Create DataEntity (even if no fields, as it might have inherited fields)
            String tableName = tableName(csharpClass, tableNames);

            DataEntity entity = new DataEntity(
                className,
                tableName,
                ENTITY_TYPE,
                fields,
                primaryKey,
                "Entity Framework Entity: " + className
            );

            results.add(new EntityResult(entity, relationships));
            log.debug("Found Entity Framework entity: {} -> table: {} with {} fields and PK: {}",
                className, tableName, fields.size(), primaryKey != null ? primaryKey : "none");
        }

        return results;
    }

    /**
     * Creates a regex-based fallback parsing strategy for when AST parsing fails.
     * This is the Tier 2 (MEDIUM confidence) parsing strategy.
     *
     * @param entityNames set of known entity names
     * @param tableNames table names by entity, if the code has them
     * @return fallback parsing strategy
     */
    private FallbackParsingStrategy<EntityResult> createFallbackStrategy(Set<String> entityNames, Map<String, String> tableNames) {
        return (file, content) -> {
            List<EntityResult> results = new ArrayList<>();

            // Extract class name from content
            Matcher classMatcher = CLASS_PATTERN.matcher(content);
            if (!classMatcher.find()) {
                return results;
            }

            String className = classMatcher.group(1);

            // Only process if this is a known entity
            if (!entityNames.contains(className)) {
                return results;
            }

            // Extract properties using regex
            List<DataEntity.Field> fields = new ArrayList<>();
            List<Relationship> relationships = new ArrayList<>();

            Matcher propertyMatcher = PROPERTY_PATTERN.matcher(content);
            while (propertyMatcher.find()) {
                String type = propertyMatcher.group(1);
                String name = propertyMatcher.group(2);

                // Skip navigation properties
                if (type.startsWith(ICOLLECTION_TYPE) || type.startsWith(LIST_TYPE) || entityNames.contains(type)) {
                    // This is a navigation property - create relationship
                    if (type.startsWith(ICOLLECTION_TYPE) || type.startsWith(LIST_TYPE)) {
                        String targetEntity = extractGenericType(type);
                        if (targetEntity != null && entityNames.contains(targetEntity)) {
                            addRelationship(className, targetEntity, ONE_TO_MANY_DESCRIPTION, relationships);
                        }
                    } else if (entityNames.contains(type)) {
                        addRelationship(className, type, MANY_TO_ONE_DESCRIPTION, relationships);
                    }
                } else {
                    // Regular field
                    String sqlType = mapCSharpTypeToSql(type);
                    boolean nullable = type.contains("?");
                    fields.add(new DataEntity.Field(name, sqlType, nullable, null));
                }
            }

            // Try to find primary key
            String primaryKey = null;
            if (content.matches("(?s).*\\bpublic\\s+int\\s+Id\\s*\\{.*")) {
                primaryKey = "Id";
            } else if (content.matches("(?s).*\\bpublic\\s+int\\s+" + className + "Id\\s*\\{.*")) {
                primaryKey = className + "Id";
            }

            String tableName = tableNames.getOrDefault(className, toPlural(className));
            DataEntity entity = new DataEntity(
                className,
                tableName,
                ENTITY_TYPE,
                fields,
                primaryKey,
                "Entity Framework Entity: " + className
            );

            results.add(new EntityResult(entity, relationships));
            log.debug("Fallback parsing found entity: {} -> {}", className, tableName);
            return results;
        };
    }

    /**
     * Collects entity names from DbContext's DbSet properties.
     */
    private boolean collectEntityNamesFromDbContext(
        Path file, Set<String> entityNames, Map<String, String> tableNames, Map<String, List<Path>> contextsOfEntity
    ) throws IOException {
        String content = SourceText.withoutComments(readFileContent(file));

        Matcher dbContextMatcher = DBCONTEXT_PATTERN.matcher(content);
        boolean hasEntities = false;
        if (dbContextMatcher.find()) {
            Matcher dbSetMatcher = DBSET_PATTERN.matcher(content);
            while (dbSetMatcher.find()) {
                String entityType = dbSetMatcher.group(1);
                hasEntities = true;
                entityNames.add(entityType);
                contextsOfEntity.computeIfAbsent(entityType, name -> new ArrayList<>()).add(file);
                tableNames.putIfAbsent(entityType, dbSetMatcher.group(2));
                log.debug("Found entity from DbContext: {}", entityType);
            }
        }
        return hasEntities;
    }

    /** Rates how near two files are: first by the folders they share, then by how alike the next folders are, as in Shop.Data and Shop.Domain. */
    private static int closeness(Path one, Path other) {
        int folders = 0;
        int last = Math.min(one.getNameCount(), other.getNameCount()) - 1;
        while (folders < last && one.getName(folders).equals(other.getName(folders))) {
            folders++;
        }
        String first = folders < last ? one.getName(folders).toString() : "";
        String second = folders < last ? other.getName(folders).toString() : "";
        int letters = 0;
        while (letters < Math.min(first.length(), second.length()) && first.charAt(letters) == second.charAt(letters)) {
            letters++;
        }
        return folders * 1000 + Math.min(letters, 999);
    }

    /** Checks whether a file is the nearest one with that class for a context that has the entity. */
    private static boolean isClosest(Path file, List<Path> contexts, List<Path> candidates) {
        return contexts == null || candidates.size() < 2 || contexts.stream().anyMatch(context ->
            closeness(context, file) >= candidates.stream().mapToInt(candidate -> closeness(context, candidate)).max().orElse(0));
    }

    /** Adds relations that are only in the configuration: {@code builder.HasOne<Payment>().WithMany()}. */
    private void addConfiguredRelations(
        String content, Set<String> entityNames, Map<String, List<Path>> filesOfClass, List<Relationship> relationships
    ) throws IOException {
        if (!content.contains(".Has")) {
            return;
        }
        String code = SourceText.withoutComments(content);
        List<MatchResult> entities = CONFIGURED_ENTITY.matcher(code).results().toList();
        for (int i = 0; i < entities.size(); i++) {
            String entity = entities.get(i).group(1);
            int end = i + 1 < entities.size() ? entities.get(i + 1).start() : code.length();
            Matcher relation = CONFIGURED_RELATION.matcher(code).region(entities.get(i).end(), end);
            while (relation.find()) {
                String property = relation.group(3) != null ? relation.group(3) : relation.group(4);
                String target = relation.group(2) != null ? relation.group(2) : typeOf(property, filesOfClass.getOrDefault(entity, List.of()));
                boolean isList = "Many".equals(relation.group(1));
                boolean isJoinTable = isList && "Many".equals(relation.group(5));
                if (target != null && !isJoinTable && entityNames.contains(entity) && entityNames.contains(target)) {
                    relationships.add(new Relationship(isList ? target : entity, isList ? entity : target, RelationshipType.DEPENDS_ON,
                        MANY_TO_ONE_DESCRIPTION, RELATIONSHIP_SOURCE));
                }
            }
        }
    }

    /** Adds indexes that are in the configuration: {@code builder.HasIndex(order => order.Number).IsUnique()}. */
    private static void addConfiguredIndexes(String content, List<DataEntity> tables) {
        if (!content.contains("HasIndex(") && !content.contains("[Index(")) {
            return;
        }
        String code = SourceText.withoutComments(content);
        List<MatchResult> entities = CONFIGURED_ENTITY.matcher(code).results().toList();
        for (int i = 0; i < entities.size(); i++) {
            int end = i + 1 < entities.size() ? entities.get(i + 1).start() : code.length();
            Matcher index = CONFIGURED_INDEX.matcher(code).region(entities.get(i).end(), end);
            while (index.find()) {
                addIndex(tables, entities.get(i).group(1), MEMBER.matcher(index.group(1)).results().map(name -> name.group(1)).toList(),
                    code.substring(index.end(), Math.min(end, code.indexOf(';', index.end()) < 0 ? end : code.indexOf(';', index.end()))).contains(".IsUnique()"));
            }
        }
        CLASS_INDEX.matcher(code).results().forEach(index -> addIndex(tables, index.group(2), Pattern.compile("nameof\\((?:\\w+\\.)?(\\w+)\\)|\"(\\w+)\"")
            .matcher(index.group(1).replaceAll("Name\\s*=\\s*\"[^\"]*\"", "")).results().map(name -> name.group(1) != null ? name.group(1) : name.group(2)).toList(),
            index.group(1).matches("(?s).*IsUnique\\s*=\\s*true.*")));
    }

    private static void addIndex(List<DataEntity> tables, String entity, List<String> columns, boolean unique) {
        DataEntity.Index index = new DataEntity.Index(columns, unique);
        tables.replaceAll(table -> !table.componentId().equals(entity) || columns.isEmpty() || table.indexes().contains(index) ? table
            : table.withIndexes(Stream.concat(table.indexes().stream(), Stream.of(index)).toList()));
    }

    /** Returns the entity that a property refers to. Read from the text, because such a property often can't be set, as in {@code Buyer Buyer { get; }}. */
    private String typeOf(String property, List<Path> files) throws IOException {
        if (property == null || files.isEmpty()) {
            return null;
        }
        Matcher type = Pattern.compile("([\\w.]+)\\??>?\\??\\s+" + property + "\\s*(?:\\{|=>)")
            .matcher(SourceText.withoutComments(readFileContent(files.getFirst())));
        return type.find() ? type.group(1).replaceFirst("^.*\\.", "") : null;
    }

    private void collectTableNames(Path file, Map<String, String> tableNames) throws IOException {
        String content = readFileContent(file);
        if (!content.contains(".ToTable(")) {
            return;
        }
        List<MatchResult> entities = CONFIGURED_ENTITY.matcher(content).results().toList();
        for (int i = 0; i < entities.size(); i++) {
            int end = i + 1 < entities.size() ? entities.get(i + 1).start() : content.length();
            Matcher table = TO_TABLE.matcher(content).region(entities.get(i).end(), end);
            if (table.find()) {
                tableNames.put(entities.get(i).group(1), table.group(1));
            }
        }
    }

    private String tableName(DotNetAst.CSharpClass type, Map<String, String> tableNames) {
        return type.attributes().stream().filter(attribute -> attribute.name().equals("Table") && !attribute.arguments().isEmpty())
            .findFirst().flatMap(attribute -> SourceText.literal(attribute.arguments().getFirst()))
            .orElseGet(() -> tableNames.getOrDefault(type.name(), toPlural(type.name())));
    }

    /** Checks for a key by convention: {@code UserId}, or {@code AuthorId} next to {@code User Author}. */
    private static boolean hasKeyTo(DotNetAst.CSharpClass type, String target) {
        if (type == null) {
            return false;
        }
        Set<String> names = type.properties().stream().map(DotNetAst.Property::name).collect(Collectors.toSet());
        return names.contains(target + "Id") || type.properties().stream()
            .anyMatch(property -> withoutNullable(property.type()).equals(target) && names.contains(property.name() + "Id"));
    }

    /**
     * Adds classes that are only reachable from an entity. Their table has the name of the class.
     */
    private void addReachableEntities(
        Set<String> entityNames, Map<String, String> tableNames, Map<String, DotNetAst.CSharpClass> classesByName
    ) {
        Deque<String> open = new ArrayDeque<>(tableNames.keySet());
        while (!open.isEmpty()) {
            DotNetAst.CSharpClass entity = classesByName.get(open.pop());
            if (entity == null) {
                continue;
            }
            for (DotNetAst.Property property : entity.properties()) {
                String type = isCollection(property.type()) ? extractGenericType(property.type()) : withoutNullable(property.type());
                DotNetAst.CSharpClass target = type == null ? null : classesByName.get(type);
                boolean isMapped = property.attributes().stream().noneMatch(attribute -> attribute.name().equals("NotMapped"));
                if (target != null && isMapped && !entityNames.contains(type) && target.properties().stream()
                    .anyMatch(key -> key.name().equals("Id") || key.name().equals(type + "Id"))) {
                    entityNames.add(type);
                    tableNames.putIfAbsent(type, type);
                    open.push(type);
                }
            }
        }
    }

    /**
     * Turns lists of children around if the children have the key, and leaves those out that repeat a key.
     */
    private static List<Relationship> keys(List<Relationship> relationships, Map<String, DotNetAst.CSharpClass> classesByName) {
        List<Relationship> keys = relationships.stream().map(link -> {
            boolean isList = ONE_TO_MANY_DESCRIPTION.equals(link.description());
            boolean isReverse = (isList || MANY_TO_ONE_DESCRIPTION.equals(link.description()))
                && hasKeyTo(classesByName.get(link.targetId()), link.sourceId())
                && (isList || !hasKeyTo(classesByName.get(link.sourceId()), link.targetId()));
            return isReverse
                ? new Relationship(link.targetId(), link.sourceId(), link.type(), MANY_TO_ONE_DESCRIPTION, link.technology()) : link;
        }).distinct().toList();
        return InverseRelationships.remove(keys, link -> ONE_TO_MANY_DESCRIPTION.equals(link.description()));
    }

    /**
     * Collects entity names from OnModelCreating Fluent API configurations.
     *
     * <p>Patterns detected:</p>
     * <ul>
     *   <li>{@code modelBuilder.Entity<User>()}</li>
     *   <li>{@code modelBuilder.Entity<Order>(entity => {...})}</li>
     * </ul>
     */
    private void collectEntityNamesFromFluentApi(Path file, Set<String> entityNames) throws IOException {
        String content = readFileContent(file);

        // Pattern: modelBuilder.Entity<EntityName>
        Pattern fluentApiPattern = Pattern.compile("modelBuilder\\.Entity<(\\w+)>", Pattern.DOTALL);
        Matcher matcher = fluentApiPattern.matcher(content);

        while (matcher.find()) {
            String entityType = matcher.group(1);
            entityNames.add(entityType);
            log.debug("Found entity from Fluent API: {}", entityType);
        }
    }

    /**
     * Builds a map of class names to their base classes.
     *
     * @param file the C# file to parse
     * @param baseClassMap map to populate with class-to-base-class relationships
     */
    private void buildInheritanceMap(Path file, Map<String, String> baseClassMap) throws IOException {
        List<DotNetAst.CSharpClass> classes = parseAstFile(file);

        for (DotNetAst.CSharpClass csharpClass : classes) {
            String className = csharpClass.name();
            List<String> baseClasses = csharpClass.baseClasses();

            if (!baseClasses.isEmpty()) {
                // Store the first base class (C# only supports single inheritance for classes)
                String baseClass = baseClasses.get(0);
                baseClassMap.put(className, baseClass);
                log.debug("Inheritance: {} extends {}", className, baseClass);
            }
        }
    }

    /**
     * Detects entities through inheritance patterns.
     *
     * <p>Common patterns in EF Core projects:</p>
     * <ul>
     *   <li>Classes inheriting from BaseEntity</li>
     *   <li>Classes inheriting from AuditableEntity</li>
     *   <li>Classes inheriting from Entity</li>
     *   <li>Any class that inherits from a class already identified as an entity</li>
     * </ul>
     *
     * @param file the C# file to parse
     * @param entityNames set of known entity names (will be updated)
     * @param baseClassMap map of class-to-base-class relationships
     */
    private void collectEntityNamesFromInheritance(Path file, Set<String> entityNames,
                                                   Map<String, String> baseClassMap) throws IOException {
        List<DotNetAst.CSharpClass> classes = parseAstFile(file);

        // Common base entity class names
        Set<String> commonBaseEntityNames = Set.of(
            "BaseEntity", "Entity", "AuditableEntity", "EntityBase",
            "BaseAuditableEntity", "AuditEntity", "DomainEntity"
        );

        for (DotNetAst.CSharpClass csharpClass : classes) {
            String className = csharpClass.name();
            List<String> baseClasses = csharpClass.baseClasses();

            // Skip if already identified as an entity
            if (entityNames.contains(className)) {
                continue;
            }

            if (MESSAGE.matcher(className).matches()) {
                continue;
            }

            // Skip DbContext classes
            if (baseClasses.stream().anyMatch(base -> base.contains("DbContext"))) {
                continue;
            }

            // Check if inherits from a common base entity class
            for (String baseClass : baseClasses) {
                if (commonBaseEntityNames.contains(baseClass) ||
                    commonBaseEntityNames.stream().anyMatch(baseClass::endsWith)) {
                    entityNames.add(className);
                    log.debug("Found entity by inheritance: {} extends {}", className, baseClass);
                    break;
                }
            }

            // Check if inherits from an already-known entity
            for (String baseClass : baseClasses) {
                if (entityNames.contains(baseClass)) {
                    entityNames.add(className);
                    log.debug("Found entity by entity inheritance: {} extends {}", className, baseClass);
                    break;
                }
            }
        }
    }

    /**
     * Extracts entity fields from AST, filtering out navigation properties.
     */
    private List<DataEntity.Field> extractEntityFieldsFromAst(
        DotNetAst.CSharpClass csharpClass, Set<String> entityNames, Map<String, DotNetAst.CSharpClass> classesByName, int depth
    ) {
        List<DataEntity.Field> fields = new ArrayList<>();

        for (DotNetAst.Property property : csharpClass.properties()) {
            String type = property.type();
            String name = property.name();

            // Skip navigation properties
            if (isNavigationProperty(type, entityNames)) {
                continue;
            }

            String sqlType = mapCSharpTypeToSql(type);
            boolean nullable = type.contains("?");

            // Owned types are columns of the same table, or a JSON document in one column
            DotNetAst.CSharpClass owned = classesByName.get(type.replaceAll("^[\\w.]+<|[>?]", ""));
            DataEntity.Field field = new DataEntity.Field(name, sqlType, nullable, null, owned == null || depth > 3 || owned == csharpClass ? List.of()
                : extractEntityFieldsFromAst(withInheritedProperties(owned, classesByName), entityNames, classesByName, depth + 1));
            fields.add(field);

            log.debug("Found field: {}.{} ({})", csharpClass.name(), name, sqlType);
        }

        return fields;
    }

    /**
     * Determines if a property has the [Key] attribute.
     */
    private boolean hasKeyAttribute(DotNetAst.Property property) {
        return property.attributes().stream()
            .anyMatch(attr -> "Key".equals(attr.name()));
    }

    /**
     * Determines if a field is a primary key by EF convention or [Key] attribute.
     *
     * <p>EF Core conventions:
     * <ul>
     *   <li>Field named "Id" (case-insensitive)</li>
     *   <li>Field named "{ClassName}Id" (case-insensitive)</li>
     *   <li>Field decorated with [Key] attribute</li>
     * </ul>
     *
     * @param property the property to check
     * @param className the entity class name
     * @return true if this property is a primary key
     */
    private boolean isPrimaryKeyByConvention(DotNetAst.Property property, String className) {
        String propertyName = property.name();

        // Check for [Key] attribute
        if (hasKeyAttribute(property)) {
            return true;
        }

        // EF convention: "Id"
        if ("Id".equalsIgnoreCase(propertyName)) {
            return true;
        }

        // EF convention: "{ClassName}Id"
        String conventionName = className + "Id";
        if (conventionName.equalsIgnoreCase(propertyName)) {
            return true;
        }

        return false;
    }

    /**
     * Adds the properties of base classes, which Entity Framework maps to columns of the same table.
     */
    private static DotNetAst.CSharpClass withInheritedProperties(
        DotNetAst.CSharpClass type, Map<String, DotNetAst.CSharpClass> classesByName
    ) {
        Map<String, DotNetAst.Property> properties = new LinkedHashMap<>();
        type.properties().forEach(property -> properties.put(property.name(), property));
        Set<String> visited = new HashSet<>(Set.of(type.name()));
        DotNetAst.CSharpClass current = type;
        while (current != null) {
            current = current.baseClasses().stream()
                .map(base -> base.replaceFirst("<.*", ""))
                .filter(classesByName::containsKey)
                .filter(visited::add)
                .findFirst().map(classesByName::get).orElse(null);
            if (current != null) {
                current.properties().forEach(property -> properties.putIfAbsent(property.name(), property));
            }
        }
        return new DotNetAst.CSharpClass(type.name(), type.baseClasses(), List.copyOf(properties.values()),
            type.methods(), type.attributes(), type.namespace());
    }

    private static boolean isCollection(String type) {
        return COLLECTION_TYPE_PATTERN.matcher(type).find();
    }

    private static String withoutNullable(String type) {
        return type.replace("?", "");
    }

    /**
     * Determines if a type is a navigation property.
     */
    private boolean isNavigationProperty(String type, Set<String> entityNames) {
        return isCollection(type) || entityNames.contains(withoutNullable(type));
    }

    /**
     * Finds the primary key field from the class properties using EF conventions and [Key] attribute.
     *
     * @param csharpClass the entity class
     * @return the primary key field name, or null if not found
     */
    private String findPrimaryKeyFromProperties(DotNetAst.CSharpClass csharpClass) {
        String className = csharpClass.name();

        // Check all properties for primary key
        for (DotNetAst.Property property : csharpClass.properties()) {
            // Skip navigation properties
            String type = property.type();
            if (isCollection(type)) {
                continue;
            }

            if (isPrimaryKeyByConvention(property, className)) {
                log.debug("Detected primary key: {}.{}", className, property.name());
                return property.name();
            }
        }

        log.debug("No primary key detected for entity: {}", className);
        return null;
    }

    /**
     * Extracts navigation relationships from AST properties.
     */
    private void extractNavigationRelationshipsFromAst(DotNetAst.CSharpClass csharpClass,
                                                       Set<String> entityNames, List<Relationship> relationships) {
        String className = csharpClass.name();

        for (DotNetAst.Property property : csharpClass.properties()) {
            String type = property.type();

            // Check for collection navigation properties (one-to-many)
            if (isCollection(type)) {
                // Extract generic type parameter
                String targetEntity = extractGenericType(type);
                if (targetEntity != null && entityNames.contains(targetEntity)) {
                    addRelationship(className, targetEntity, ONE_TO_MANY_DESCRIPTION, relationships);
                }
            }
            // Check for single navigation properties (many-to-one)
            else if (entityNames.contains(withoutNullable(type))) {
                addRelationship(className, withoutNullable(type), MANY_TO_ONE_DESCRIPTION, relationships);
            }
        }
    }

    /**
     * Extracts generic type parameter from a generic type (e.g., "ICollection<Post>" -> "Post").
     */
    private String extractGenericType(String type) {
        int start = type.indexOf('<');
        int end = type.lastIndexOf('>');
        if (start != -1 && end != -1 && end > start) {
            return withoutNullable(type.substring(start + 1, end).trim());
        }
        return null;
    }

    /**
     * Adds a relationship between two entities.
     */
    private void addRelationship(String sourceEntity, String targetEntity, String description, 
                                List<Relationship> relationships) {
        Relationship rel = new Relationship(
            sourceEntity,
            targetEntity,
            RelationshipType.DEPENDS_ON,
            description,
            RELATIONSHIP_SOURCE
        );
        
        relationships.add(rel);
        log.debug("Found relationship: {} -> {} ({})", sourceEntity, targetEntity, description);
    }

    /**
     * Maps C# types to SQL types.
     */
    private String mapCSharpTypeToSql(String csharpType) {
        // Remove nullable modifier
        csharpType = csharpType.replace("?", "");

        return switch (csharpType.toLowerCase()) {
            case "int", "int32" -> "INTEGER";
            case "long", "int64" -> "BIGINT";
            case "short", "int16" -> "SMALLINT";
            case "byte" -> "TINYINT";
            case "bool", "boolean" -> "BOOLEAN";
            case "string" -> "NVARCHAR";
            case "datetime" -> "DATETIME";
            case "datetimeoffset" -> "DATETIMEOFFSET";
            case "decimal" -> "DECIMAL";
            case "double" -> "FLOAT";
            case "float", "single" -> "REAL";
            case "guid" -> "UNIQUEIDENTIFIER";
            case "byte[]" -> "VARBINARY";
            case "timespan" -> "TIME";
            default -> csharpType.toUpperCase();
        };
    }

    /**
     * Simple pluralization (EF convention).
     * This is a basic implementation - EF uses more sophisticated rules.
     */
    private String toPlural(String singular) {
        if (singular.endsWith("y")) {
            return singular.substring(0, singular.length() - 1) + "ies";
        } else if (singular.endsWith("s") || singular.endsWith("x") ||
                   singular.endsWith("ch") || singular.endsWith("sh")) {
            return singular + "es";
        } else {
            return singular + "s";
        }
    }
}
