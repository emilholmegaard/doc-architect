package com.docarchitect.core.generator.impl;

import com.docarchitect.core.generator.DiagramType;
import com.docarchitect.core.generator.GeneratedDiagram;
import com.docarchitect.core.generator.GeneratorConfig;
import com.docarchitect.core.model.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.*;

/**
 * Unit tests for {@link MermaidGenerator}.
 */
class MermaidGeneratorTest {

    private MermaidGenerator generator;
    private GeneratorConfig config;

    @BeforeEach
    void setUp() {
        generator = new MermaidGenerator();
        config = GeneratorConfig.defaults();
    }

    @Test
    void getId_returnsCorrectId() {
        assertThat(generator.getId()).isEqualTo("mermaid");
    }

    @Test
    void getDisplayName_returnsCorrectName() {
        assertThat(generator.getDisplayName()).isEqualTo("Mermaid Diagram Generator");
    }

    @Test
    void getFileExtension_returnsMd() {
        assertThat(generator.getFileExtension()).isEqualTo("md");
    }

    @Test
    void getSupportedDiagramTypes_returnsAllSupportedTypes() {
        var types = generator.getSupportedDiagramTypes();

        assertThat(types).contains(
            DiagramType.C4_CONTEXT,
            DiagramType.C4_CONTAINER,
            DiagramType.C4_COMPONENT,
            DiagramType.DEPENDENCY_GRAPH,
            DiagramType.ER_DIAGRAM,
            DiagramType.MESSAGE_FLOW,
            DiagramType.SEQUENCE
        );
    }

    @Test
    void generate_withNullModel_throwsException() {
        assertThatThrownBy(() ->
            generator.generate(null, DiagramType.C4_CONTEXT, config)
        ).isInstanceOf(NullPointerException.class);
    }

    @Test
    void generate_withNullType_throwsException() {
        ArchitectureModel model = createSimpleModel();

        assertThatThrownBy(() ->
            generator.generate(model, null, config)
        ).isInstanceOf(NullPointerException.class);
    }

    @Test
    void generate_withNullConfig_throwsException() {
        ArchitectureModel model = createSimpleModel();

        assertThatThrownBy(() ->
            generator.generate(model, DiagramType.C4_CONTEXT, null)
        ).isInstanceOf(NullPointerException.class);
    }

    @Test
    void generate_withUnsupportedType_throwsException() {
        ArchitectureModel model = createSimpleModel();

        assertThatThrownBy(() ->
            generator.generate(model, DiagramType.DEPLOYMENT, config)
        ).isInstanceOf(IllegalArgumentException.class)
         .hasMessageContaining("Unsupported diagram type");
    }

    @Test
    void generate_c4Context_withEmptyModel_generatesPlaceholder() {
        ArchitectureModel model = new ArchitectureModel(
            "TestProject", "1.0", List.of(), List.of(), List.of(),
            List.of(), List.of(), List.of(), List.of(), null, null
        );

        GeneratedDiagram diagram = generator.generate(model, DiagramType.C4_CONTEXT, config);

        assertThat(diagram.name()).isEqualTo("c4-context");
        assertThat(diagram.fileExtension()).isEqualTo("md");
        assertThat(diagram.content())
            .contains("```mermaid")
            .contains("C4 Context Diagram")
            .contains("No components found");
    }

    @Test
    void generate_c4Context_withComponents_generatesValidDiagram() {
        Component service = new Component(
            "svc1", "UserService", ComponentType.SERVICE,
            "Manages users", "Spring Boot", "repo1", Map.of()
        );

        Component database = new Component(
            "db1", "UserDatabase", ComponentType.SERVICE, "Stores users", "PostgreSQL", "repo1", Map.of()
        );

        Relationship rel = new Relationship(
            "svc1", "db1", RelationshipType.USES, "Stores data", "JDBC"
        );

        ArchitectureModel model = new ArchitectureModel(
            "TestProject", "1.0", List.of(), List.of(service, database), List.of(),
            List.of(rel), List.of(), List.of(), List.of(), null, null
        );

        assertThat(generator.generate(model, DiagramType.C4_CONTEXT, config).content())
            .contains("<b>TestProject</b><br/>Software system<br/>2 services");
        assertThat(generator.generate(model, DiagramType.C4_CONTAINER, config).content())
            .contains("UserService", "c_svc1 --> c_db1");
    }

    @Test
    void generate_c4Container_withComponents_generatesValidDiagram() {
        Component service = new Component(
            "svc1", "UserService", ComponentType.SERVICE,
            "Manages users", "Spring Boot", "repo1", Map.of()
        );

        ArchitectureModel model = new ArchitectureModel(
            "TestProject", "1.0", List.of(), List.of(service), List.of(),
            List.of(), List.of(), List.of(), List.of(), null, null
        );

        GeneratedDiagram diagram = generator.generate(model, DiagramType.C4_CONTAINER, config);

        assertThat(diagram.name()).isEqualTo("c4-container");
        assertThat(diagram.content())
            .contains("C4 Container Diagram")
            .contains("UserService")
            .contains("Spring Boot");
    }

    @Test
    void generate_c4Component_withComponents_generatesValidDiagram() {
        Component service = new Component(
            "svc1", "UserService", ComponentType.SERVICE,
            "Manages users", "Spring Boot", "repo1", Map.of()
        );

        ArchitectureModel model = new ArchitectureModel(
            "TestProject", "1.0", List.of(), List.of(service), List.of(),
            List.of(), List.of(), List.of(), List.of(), null, null
        );

        GeneratedDiagram diagram = generator.generate(model, DiagramType.C4_COMPONENT, config);

        assertThat(diagram.name()).isEqualTo("c4-component");
        assertThat(diagram.content())
            .contains("C4 Component Diagram")
            .contains("No parts inside the services were found");
    }

    @Test
    void generate_dependencyGraph_withEmptyModel_generatesPlaceholder() {
        ArchitectureModel model = new ArchitectureModel(
            "TestProject", "1.0", List.of(), List.of(), List.of(),
            List.of(), List.of(), List.of(), List.of(), null, null
        );

        GeneratedDiagram diagram = generator.generate(model, DiagramType.DEPENDENCY_GRAPH, config);

        assertThat(diagram.name()).isEqualTo("dependency-graph");
        assertThat(diagram.content())
            .contains("graph LR")
            .contains("No dependencies found");
    }

    @Test
    void generate_dependencyGraph_withDependencies_generatesValidDiagram() {
        Component service = new Component(
            "svc1", "UserService", ComponentType.SERVICE,
            "Manages users", "Spring Boot", "repo1", Map.of()
        );

        Dependency dep = new Dependency(
            "svc1", "org.springframework", "spring-web", "5.3.0", "compile", true
        );

        ArchitectureModel model = new ArchitectureModel(
            "TestProject", "1.0", List.of(), List.of(service), List.of(dep),
            List.of(), List.of(), List.of(), List.of(), null, null
        );

        GeneratedDiagram diagram = generator.generate(model, DiagramType.DEPENDENCY_GRAPH, config);

        assertThat(diagram.content())
            .contains("graph LR")
            .contains("UserService")
            .contains("spring-web")
            .contains("-->");
    }

    private static Relationship references(String source, String target, String kind) {
        return new Relationship(source, target, RelationshipType.DEPENDS_ON, kind, null);
    }

    @Test
    void generate_withEntityRelationships_drawsThemOnlyInErDiagram() {
        List<DataEntity> entities = Stream.of("User", "Order", "Tag", "Profile")
            .map(name -> new DataEntity("shop." + name, name, "table",
                List.of(new DataEntity.Field("user_id", "int", false, null)), null, null)).toList();
        ArchitectureModel model = new ArchitectureModel("Shop", "1.0", List.of(), List.of(
            new Component("web", "Web", ComponentType.MODULE, null, null, null, null)), List.of(), List.of(
            references("shop.User", "Order", "OneToMany relationship"),
            references("shop.Order", "User", "ManyToOne relationship"),
            references("shop.Order", "Tag", "ManyToMany relationship"),
            references("shop.User", "Profile", "OneToOne relationship"),
            references("shop.Tag", "Profile", "SQLAlchemy relationship"),
            references("web", "core", "Project reference")), List.of(), List.of(), entities, null, null);

        String diagram = generator.generate(model, DiagramType.ER_DIAGRAM, config).content();

        assertThat(diagram).contains("USER ||--o{ ORDER", "ORDER }o--o{ TAG", "USER ||--|| PROFILE", "TAG }o--|| PROFILE")
            .contains("USER ||--o{ TAG : \"has\"").doesNotContain("ORDER }o--|| USER");
        assertThat(generator.generate(model, DiagramType.DEPENDENCY_GRAPH, config).content())
            .contains("web -.-> core").doesNotContain("Profile");
    }

    private String packageDiagram(Stream<String> dependencies) {
        List<Relationship> relationships = dependencies.map(dependency -> dependency.split(" > "))
            .map(ends -> new Relationship(ends[0], ends[1], RelationshipType.IMPORTS, null,
                (ends[0] + ends[1]).contains("/") ? "Python" : "Java")).toList();
        ArchitectureModel model = new ArchitectureModel("Shop", "1.0", List.of(), List.of(), List.of(), relationships,
            List.of(), List.of(), List.of(), null, null);
        assertThat(generator.generate(model, DiagramType.DEPENDENCY_GRAPH, config).content()).doesNotContain("-.->");
        return generator.generate(model, DiagramType.PACKAGE_DEPENDENCIES, config).content();
    }

    @Test
    void generate_packageDependencies_drawsOneDiagramForEachModule() {
        assertThat(packageDiagram(Stream.of())).contains("No package dependencies found");

        String diagram = packageDiagram(Stream.of("shop:com.shop.web > shop:com.shop.data", "app/api > app/core.gen",
            "shop:com.shop.data > shop:com.shop.web", "shop:com.shop.web > shop:com.shop", "shop:com.shop.web > lib:com.lib"));

        assertThat(diagram).contains("- `shop:com.shop.data` → `shop:com.shop.web` → `shop:com.shop.data`\n")
            .contains("## Project", "[\"api\"]", "[\"core.gen\"]")
            .contains("## shop", "[\"shop.web\"]", "[\"shop.data\"]", "[\"shop\"]", "([\"lib\"])")
            .contains("p0 <==> p1", "p1 --> ", "linkStyle 0 stroke:#d62728").doesNotContain("## lib", "combined");
    }

    @Test
    void generate_packageDependencies_listsPairsAndLanguages() {
        List<Relationship> relationships = List.of(
            new Relationship("app/Jobs", "app/Models", RelationshipType.IMPORTS, "1 file: app/Jobs/A.php", "PHP"),
            new Relationship("app/Models", "app/Jobs", RelationshipType.IMPORTS, "5 files: app/Models/B.php, c, d, ...", "PHP"),
            new Relationship("js/a", "js/b", RelationshipType.IMPORTS, "1 file: js/a/x.js", "JavaScript"),
            new Relationship("js/b", "js/c", RelationshipType.IMPORTS, "1 file: js/b/x.js", "JavaScript"),
            new Relationship("js/c", "js/a", RelationshipType.IMPORTS, "1 file: js/c/x.js", "JavaScript"));
        ArchitectureModel model = new ArchitectureModel("Shop", "1.0", List.of(), List.of(), List.of(), relationships,
            List.of(), List.of(), List.of(), null, null);

        assertThat(generator.generate(model, DiagramType.PACKAGE_DEPENDENCIES, config).content())
            .contains("| `app/Models` | `app/Jobs` | 5 | 1 | `app/Jobs/A.php` |", "## Project (PHP)", "## Project (JavaScript)", "p0 ==> p1")
            .doesNotContain("| `js/", "`...`");
    }

    @Test
    void generate_packageDependencies_combinesPackagesOfLargeModules() {
        String diagram = packageDiagram(IntStream.range(0, 300).boxed()
            .flatMap(i -> Stream.of("app/web/w" + i + " > app/data/d" + i, "app/web/w" + i + " > app/web/w" + (i + 1))));

        assertThat(diagram).contains("this module has 600 dependencies", "p0[\"web\"]\n  p1[\"data\"]\n  p0 --> p1\n```");

        String oneRoot = packageDiagram(IntStream.range(0, 100).boxed()
            .flatMap(i -> Stream.of("app/a" + i + "/x > app/b/x", "manage > app/b/x")));
        assertThat(oneRoot).as("combining more would leave one arrow").contains("[\"app/a99\"]").contains("combined");
    }

    @Test
    void generate_erDiagram_withEmptyModel_generatesPlaceholder() {
        ArchitectureModel model = new ArchitectureModel(
            "TestProject", "1.0", List.of(), List.of(), List.of(),
            List.of(), List.of(), List.of(), List.of(), null, null
        );

        GeneratedDiagram diagram = generator.generate(model, DiagramType.ER_DIAGRAM, config);

        assertThat(diagram.name()).isEqualTo("er-diagram");
        assertThat(diagram.content())
            .contains("erDiagram")
            .contains("No data entities found");
    }

    @Test
    void generate_erDiagram_withEntities_generatesValidDiagram() {
        DataEntity.Field field1 = new DataEntity.Field("id", "bigint", false, "Primary key");
        DataEntity.Field field2 = new DataEntity.Field("name", "varchar", false, "User name");

        DataEntity entity = new DataEntity(
            "svc1", "users", "table", List.of(field1, field2), "id", "User table"
        );

        ArchitectureModel model = new ArchitectureModel(
            "TestProject", "1.0", List.of(), List.of(), List.of(),
            List.of(), List.of(), List.of(), List.of(entity), null, null
        );

        GeneratedDiagram diagram = generator.generate(model, DiagramType.ER_DIAGRAM, config);

        assertThat(diagram.content())
            .contains("erDiagram")
            .contains("USERS")
            .contains("bigint id")
            .contains("varchar name");
    }

    @Test
    void generate_erDiagram_onlyPrimaryKeyFieldMarkedAsPK() {
        // Create entity fields - only Id should be marked as PK
        DataEntity.Field idField = new DataEntity.Field("Id", "INTEGER", false, null);
        DataEntity.Field nameField = new DataEntity.Field("Name", "NVARCHAR", false, null);
        DataEntity.Field descField = new DataEntity.Field("Description", "NVARCHAR", true, null);
        DataEntity.Field priceField = new DataEntity.Field("Price", "DECIMAL", false, null);

        DataEntity entity = new DataEntity(
            "CatalogItem",
            "CatalogItems",
            "table",
            List.of(idField, nameField, descField, priceField),
            "Id",  // Primary key
            "Catalog item entity"
        );

        ArchitectureModel model = new ArchitectureModel(
            "TestProject", "1.0", List.of(), List.of(), List.of(),
            List.of(), List.of(), List.of(), List.of(entity), null, null
        );

        GeneratedDiagram diagram = generator.generate(model, DiagramType.ER_DIAGRAM, config);

        String content = diagram.content();

        // Verify only Id field is marked with PK
        assertThat(content)
            .contains("erDiagram")
            .contains("CATALOGITEMS")
            .contains("INTEGER Id PK")
            .doesNotContain("NVARCHAR Name PK")
            .doesNotContain("NVARCHAR Description PK")
            .doesNotContain("DECIMAL Price PK");

        // Verify regular fields are present without PK marker
        assertThat(content)
            .contains("NVARCHAR Name")
            .contains("NVARCHAR Description")
            .contains("DECIMAL Price");
    }

    @Test
    void generate_erDiagram_noPrimaryKeyDefined_noFieldsMarkedAsPK() {
        DataEntity.Field field1 = new DataEntity.Field("name", "varchar", false, null);
        DataEntity.Field field2 = new DataEntity.Field("email", "varchar", false, null);

        DataEntity entity = new DataEntity(
            "svc1", "contacts", "table", List.of(field1, field2), null, "Contact table"
        );

        ArchitectureModel model = new ArchitectureModel(
            "TestProject", "1.0", List.of(), List.of(), List.of(),
            List.of(), List.of(), List.of(), List.of(entity), null, null
        );

        GeneratedDiagram diagram = generator.generate(model, DiagramType.ER_DIAGRAM, config);

        String content = diagram.content();

        // Verify no fields are marked as PK
        assertThat(content)
            .contains("erDiagram")
            .contains("CONTACTS")
            .contains("varchar name")
            .contains("varchar email")
            .doesNotContain(" PK");
    }

    @Test
    void generate_messageFlow_withEmptyModel_generatesPlaceholder() {
        ArchitectureModel model = new ArchitectureModel(
            "TestProject", "1.0", List.of(), List.of(), List.of(),
            List.of(), List.of(), List.of(), List.of(), null, null
        );

        GeneratedDiagram diagram = generator.generate(model, DiagramType.MESSAGE_FLOW, config);

        assertThat(diagram.name()).isEqualTo("message-flow");
        assertThat(diagram.content())
            .contains("graph TB")
            .contains("No message flows found");
    }

    @Test
    void generate_messageFlow_withFlows_generatesValidDiagram() {
        Component publisher = new Component(
            "pub1", "Publisher", ComponentType.SERVICE,
            null, "Spring Boot", "repo1", Map.of()
        );

        Component subscriber = new Component(
            "sub1", "Subscriber", ComponentType.SERVICE,
            null, "Spring Boot", "repo2", Map.of()
        );

        MessageFlow flow = new MessageFlow(
            "pub1", "sub1", "user.created", "UserCreatedEvent", "UserSchema", "kafka"
        );

        ArchitectureModel model = new ArchitectureModel(
            "TestProject", "1.0", List.of(), List.of(publisher, subscriber), List.of(),
            List.of(), List.of(), List.of(flow), List.of(), null, null
        );

        GeneratedDiagram diagram = generator.generate(model, DiagramType.MESSAGE_FLOW, config);

        assertThat(diagram.content())
            .contains("graph TB")
            .contains("Publisher")
            .contains("Subscriber")
            .contains("user.created");
    }

    @Test
    void generate_sequence_withEmptyModel_generatesPlaceholder() {
        ArchitectureModel model = new ArchitectureModel(
            "TestProject", "1.0", List.of(), List.of(), List.of(),
            List.of(), List.of(), List.of(), List.of(), null, null
        );

        GeneratedDiagram diagram = generator.generate(model, DiagramType.SEQUENCE, config);

        assertThat(diagram.name()).isEqualTo("sequence");
        assertThat(diagram.content())
            .contains("sequenceDiagram")
            .contains("No API endpoints found");
    }

    @Test
    void generate_sequence_withEndpoints_generatesValidDiagram() {
        Component service = new Component(
            "svc1", "UserService", ComponentType.SERVICE,
            null, "Spring Boot", "repo1", Map.of()
        );

        ApiEndpoint endpoint = new ApiEndpoint(
            "svc1", ApiType.REST, "/users", "GET", "Get all users", null, null, "Bearer"
        );

        ArchitectureModel model = new ArchitectureModel(
            "TestProject", "1.0", List.of(), List.of(service), List.of(),
            List.of(), List.of(endpoint), List.of(), List.of(), null, null
        );

        GeneratedDiagram diagram = generator.generate(model, DiagramType.SEQUENCE, config);

        assertThat(diagram.content())
            .contains("sequenceDiagram")
            .contains("Client")
            .contains("UserService")
            .contains("/users");
    }

    @Test
    void generate_escapeSpecialCharacters_handlesQuotesAndNewlines() {
        Component service = new Component(
            "svc1", "User \"Service\"", ComponentType.SERVICE,
            "Manages\nusers", "Spring Boot", "repo1", Map.of()
        );

        ArchitectureModel model = new ArchitectureModel(
            "TestProject", "1.0", List.of(), List.of(service), List.of(),
            List.of(), List.of(), List.of(), List.of(), null, null
        );

        GeneratedDiagram diagram = generator.generate(model, DiagramType.C4_CONTAINER, config);

        // Should escape quotes
        assertThat(diagram.content())
            .contains("User 'Service'")
            .doesNotContain("User \"Service\"");
    }

    /**
     * Helper method to create a simple model for testing.
     */
    private ArchitectureModel createSimpleModel() {
        return new ArchitectureModel(
            "TestProject", "1.0", List.of(), List.of(), List.of(),
            List.of(), List.of(), List.of(), List.of(), null, null
        );
    }

    private static ArchitectureModel modelWith(List<ApiEndpoint> endpoints, List<DataEntity> entities) {
        return new ArchitectureModel("Shop", "1", List.of(), List.of(), List.of(), List.of(), endpoints, List.of(), entities, null, null);
    }

    private static List<DataEntity> entities(int count, String type) {
        List<DataEntity.Field> fields = Stream.of("id", "customer_id", "a_long_name_for_a_field", "another_long_name")
            .map(name -> new DataEntity.Field(name, "String", true, null)).toList();
        return IntStream.range(0, count)
            .mapToObj(i -> new DataEntity("shop", type + i, type, fields, "id", null)).toList();
    }

    @Test
    void generate_erDiagram_showsGraphQlTypesOnlyWithoutDatabase() {
        List<DataEntity> types = entities(1, "graphql-type");
        List<DataEntity> all = new ArrayList<>(types);
        all.addAll(entities(1, "table"));

        assertThat(generator.generate(modelWith(List.of(), all), DiagramType.ER_DIAGRAM, config).content())
            .contains("TABLE0 {").doesNotContain("GRAPHQL_TYPE0").endsWith("GraphQL types are only in the entity catalog.\n");
        assertThat(generator.generate(modelWith(List.of(), types), DiagramType.ER_DIAGRAM, config).content())
            .contains("GRAPHQL_TYPE0 {").endsWith("```\n");
    }

    @Test
    void generate_erDiagram_staysBelowLimitOfMermaid() {
        assertThat(generator.generate(modelWith(List.of(), entities(500, "table")), DiagramType.ER_DIAGRAM, config).content())
            .hasSizeLessThan(50_000).contains("TABLE499 {", "customer_id", "500 of 500 entities").doesNotContain("a_long_name");
        assertThat(generator.generate(modelWith(List.of(), entities(5_000, "table")), DiagramType.ER_DIAGRAM, config).content())
            .hasSizeLessThan(50_000).contains(" of 5000 entities");
    }

    @Test
    void generate_sequence_staysBelowLimitOfMermaid() {
        List<ApiEndpoint> endpoints = IntStream.range(0, 2_000)
            .mapToObj(i -> new ApiEndpoint("shop", ApiType.REST, "/orders/" + i, "GET", "Order " + i, null, null, null)).toList();

        assertThat(generator.generate(modelWith(endpoints, List.of()), DiagramType.SEQUENCE, config).content())
            .hasSizeLessThan(50_000).contains("Response\n```\n", " of 2000 endpoints. The API catalog has all of them.");
    }
}
