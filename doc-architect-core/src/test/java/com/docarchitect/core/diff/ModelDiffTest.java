package com.docarchitect.core.diff;

import com.docarchitect.core.model.ApiSchema;
import com.docarchitect.core.diff.ModelChange.Kind;
import com.docarchitect.core.diff.ModelChange.Severity;
import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.ApiType;
import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Deployment;
import com.docarchitect.core.model.DataEntity.Field;
import com.docarchitect.core.model.Dependency;
import com.docarchitect.core.model.MessageFlow;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class ModelDiffTest {

    private static ArchitectureModel model(String response, List<Field> fields, String version, List<MessageFlow> flows) {
        return new ArchitectureModel("Shop", "1", List.of(),
            List.of(new Component("a", "Users", ComponentType.SERVICE, null, "Spring", null, null)),
            List.of(new Dependency("a", "org", "lib", version, "compile", true)), List.of(),
            List.of(new ApiEndpoint("a", ApiType.REST, "/users", "GET", null, null, response, null)),
            flows, List.of(new DataEntity("a", "users", "table", fields, "id", null)), null, null);
    }

    private static final ArchitectureModel BASE = model("User",
        List.of(new Field("id", "Long", false, null), new Field("name", "String", true, null)), "1.0",
        List.of(new MessageFlow("a", null, "orders", "Order", null, "kafka")));

    @Test
    void compare_withSameModel_findsNothing() {
        assertThat(ModelDiff.compare(BASE, BASE)).isEmpty();
        assertThat(DiffReport.toMarkdown(List.of())).contains("No changes");
    }

    @Test
    void compare_withChangedModel_separatesBreakingChanges() {
        ArchitectureModel current = model("List<User>",
            List.of(new Field("id", "String", false, null), new Field("email", "String", true, null)), "2.0", List.of());

        List<ModelChange> changes = ModelDiff.compare(BASE, current);

        assertThat(changes).extracting(ModelChange::kind, ModelChange::category, ModelChange::severity)
            .containsExactlyInAnyOrder(
                tuple(Kind.CHANGED, "API endpoint", Severity.BREAKING),
                tuple(Kind.CHANGED, "Data entity", Severity.BREAKING),
                tuple(Kind.REMOVED, "Message flow", Severity.BREAKING),
                tuple(Kind.CHANGED, "External dependency", Severity.SIGNIFICANT));
        assertThat(DiffReport.toMarkdown(changes))
            .contains("4 changes: 3 breaking, 1 significant.", "GET /users (Users)", "removed field name", "added field email",
                "type of id: Long → String", "List&lt;User>", "version: 1.0 → 2.0");
    }

    @Test
    void compare_withRemovedComponent_isBreakingAndAddedIsNot() {
        ArchitectureModel empty = new ArchitectureModel("Shop", "1", null, null, null, null, null, null, null, null, null);

        assertThat(ModelDiff.compare(BASE, empty)).filteredOn(change -> change.severity() == Severity.BREAKING)
            .extracting(ModelChange::category)
            .containsExactlyInAnyOrder("Component", "API endpoint", "Data entity", "Message flow");
        assertThat(ModelDiff.compare(empty, BASE)).isNotEmpty().noneMatch(change -> change.severity() == Severity.BREAKING);
    }

    private static Component project(String id) {
        return new Component(id, "Project " + id, ComponentType.MODULE, null, ".NET", null, null);
    }

    private static Relationship dependsOn(String source, String target) {
        return new Relationship(source, target, RelationshipType.DEPENDS_ON, "Project reference", null);
    }

    private static ArchitectureModel projects(Relationship... relationships) {
        return new ArchitectureModel("Shop", "1", null, Stream.of("a", "b", "c").map(ModelDiffTest::project).toList(),
            null, List.of(relationships), null, null, null, null, null);
    }

    @Test
    void compare_withNewInternalDependency_reportsItAndTheCycle() {
        ArchitectureModel before = projects(dependsOn("a", "b"), dependsOn("b", "c"));
        ArchitectureModel after = projects(dependsOn("a", "b"), dependsOn("b", "c"), dependsOn("c", "a"));

        assertThat(ModelDiff.compare(before, after))
            .extracting(ModelChange::kind, ModelChange::category, ModelChange::subject, ModelChange::severity)
            .containsExactly(
                tuple(Kind.ADDED, "Internal dependency", "Project c → Project a", Severity.SIGNIFICANT),
                tuple(Kind.ADDED, "Circular dependency", "Project c → Project a → Project b → Project c",
                    Severity.SIGNIFICANT));
        assertThat(ModelDiff.compare(after, after)).as("known cycles are not reported again").isEmpty();
        assertThat(ModelDiff.compare(after, before)).extracting(ModelChange::kind).containsExactly(Kind.REMOVED);
    }

    @Test
    void compare_withNewPairInAKnownCircle_reportsIt() {
        ArchitectureModel before = packages("a > b", "b > c", "c > a");
        ArchitectureModel after = packages("a > b", "b > c", "c > a", "b > a");

        assertThat(ModelDiff.compare(before, after)).extracting(ModelChange::category, ModelChange::subject, ModelChange::severity)
            .containsExactlyInAnyOrder(tuple("Package dependency", "b → a", Severity.SIGNIFICANT),
                tuple("Circular dependency", "a → b → a", Severity.SIGNIFICANT));
        assertThat(ModelDiff.compare(after, after)).isEmpty();
        assertThat(ModelDiff.compare(projects(), after)).as("baseline of a version that couldn't read the language")
            .isNotEmpty().allMatch(change -> change.severity() == Severity.MINOR);
    }

    private static ArchitectureModel packages(String... dependencies) {
        return projects(Stream.of(dependencies).map(dependency -> dependency.split(" > "))
            .map(ends -> new Relationship(ends[0], ends[1], RelationshipType.IMPORTS, "Package dependency", "Java"))
            .toArray(Relationship[]::new));
    }

    @Test
    void compare_withPackageDependencies_ratesNewOnesBetweenKnownPackagesAsSignificant() {
        ArchitectureModel before = packages("web > service", "service > data", "x > y", "y > x");
        ArchitectureModel after = packages(
            "web > service", "service > data", "x > y", "y > x", "data > web", "web > data", "web > billing", "y > web", "web > x");

        assertThat(ModelDiff.compare(before, after))
            .extracting(ModelChange::category, ModelChange::subject, ModelChange::severity)
            .containsExactlyInAnyOrder(
                tuple("Package dependency", "data → web", Severity.SIGNIFICANT),
                tuple("Package dependency", "web → data", Severity.SIGNIFICANT),
                tuple("Package dependency", "y → web", Severity.SIGNIFICANT),
                tuple("Package dependency", "web → x", Severity.SIGNIFICANT),
                tuple("Package dependency", "web → billing", Severity.MINOR),
                tuple("Circular dependency", "data → web → data", Severity.SIGNIFICANT));
        assertThat(ModelDiff.compare(after, before)).allMatch(change -> change.severity() == Severity.MINOR);
        assertThat(ModelDiff.compare(projects(), before)).as("a baseline without packages")
            .filteredOn(change -> change.category().equals("Package dependency"))
            .allMatch(change -> change.severity() == Severity.MINOR);
    }

    @Test
    void compare_withServiceCall_usesOwnCategory() {
        Relationship call = new Relationship("a", "payments", RelationshipType.CALLS, "Feign client call", "HTTP/Feign");

        assertThat(ModelDiff.compare(projects(), projects(call)))
            .extracting(ModelChange::category, ModelChange::subject)
            .containsExactly(tuple("Service call", "Project a → payments"));
    }

    private static ArchitectureModel database(String primaryKey, boolean emailIsNullable, Relationship... relationships) {
        return new ArchitectureModel("Shop", "1", null, null, null, List.of(relationships), null, null, List.of(
            new DataEntity("shop.User", "users", "table",
                List.of(new Field("id", "Long", false, null), new Field("email", "String", emailIsNullable, null)),
                primaryKey, null),
            new DataEntity("shop.Order", "orders", "table", null, "id", null)), null, null);
    }

    @Test
    void compare_withChangedKeysAndConstraints_reportsEntityChanges() {
        Relationship foreignKey = new Relationship("shop.Order", "User", RelationshipType.DEPENDS_ON, "ManyToOne", "JPA");
        Relationship back = new Relationship("shop.User", "Order", RelationshipType.DEPENDS_ON, "OneToMany", "JPA");

        List<ModelChange> changes = ModelDiff.compare(database("id", true), database("email", false, foreignKey, back));

        assertThat(changes)
            .extracting(ModelChange::category, ModelChange::subject, ModelChange::detail, ModelChange::severity)
            .containsExactly(
                tuple("Data entity", "users", "primary key: id → email; email is now required", Severity.BREAKING),
                tuple("Entity relationship", "Order → User", "", Severity.SIGNIFICANT),
                tuple("Entity relationship", "User → Order", "", Severity.SIGNIFICANT));
        assertThat(ModelDiff.compare(database("id", false), database("id", true))).singleElement()
            .satisfies(change -> assertThat(change.severity()).isEqualTo(Severity.SIGNIFICANT));
    }

    @Test
    void compare_withExternalDependencies_ratesNewAndMajorAsSignificant() {
        assertThat(severityOfUpdate("1.0.1", "1.2.0")).isEqualTo(Severity.MINOR);
        assertThat(severityOfUpdate("^1.0.1", "^2.0.0")).isEqualTo(Severity.SIGNIFICANT);
        assertThat(severityOfUpdate("${lib.version}", "2.0.0")).isEqualTo(Severity.MINOR);
        assertThat(ModelDiff.compare(dependency("junit", "1", "compile"), dependency("mongo", "1", "compile")))
            .extracting(ModelChange::severity).containsExactly(Severity.SIGNIFICANT, Severity.SIGNIFICANT);
        assertThat(ModelDiff.compare(dependency("junit", "1", "test"), dependency("mockito", "1", "test")))
            .extracting(ModelChange::severity).containsExactly(Severity.MINOR, Severity.MINOR);
    }

    private static Severity severityOfUpdate(String before, String after) {
        return ModelDiff.compare(dependency("lib", before, "compile"), dependency("lib", after, "compile"))
            .getFirst().severity();
    }

    private static ArchitectureModel dependency(String name, String version, String scope) {
        return new ArchitectureModel("Shop", "1", null, null,
            List.of(new Dependency("a", "org", name, version, scope, true)), null, null, null, null, null, null);
    }

    @Test
    void compare_withClassComponents_ratesThemAsMinor() {
        ArchitectureModel with = new ArchitectureModel("Shop", "1", null, List.of(new Component("s", "UserService",
            ComponentType.SERVICE, null, "Spring", null, Map.of("fullyQualifiedName", "shop.UserService"))),
            null, null, null, null, null, null, null);

        assertThat(ModelDiff.compare(projects(), with)).filteredOn(change -> change.subject().equals("UserService"))
            .extracting(ModelChange::severity).containsExactly(Severity.MINOR);
    }

    private static ArchitectureModel deployed(Deployment deployment) {
        return new ArchitectureModel("Shop", "1", null, List.of(new Component("a", "a", ComponentType.SERVICE, null, null, null, null)),
            null, null, null, null, null, null, deployment, null, null);
    }

    @Test
    void compare_withDeployments_reportsNewDatabasesAndCalls() {
        Component orders = new Component("orders", "orders", ComponentType.SERVICE, null, "Spring Boot", null, null);
        Component billing = new Component("billing", "billing", ComponentType.SERVICE, null, "ASP.NET Core", null, null);
        Component database = new Component("db", "db", ComponentType.DATABASE, null, "PostgreSQL", null, null);
        Deployment before = new Deployment(List.of(orders, billing), List.of());
        Deployment after = new Deployment(List.of(orders, billing, database), List.of(
            new Relationship("orders", "billing", RelationshipType.CALLS, null, "HTTP"),
            new Relationship("orders", "db", RelationshipType.USES, null, null),
            new Relationship("orders", "kafka", RelationshipType.PUBLISHES, "1 event", null)));

        assertThat(ModelDiff.compare(deployed(before), deployed(after)))
            .extracting(ModelChange::category, ModelChange::subject, ModelChange::severity)
            .containsExactly(tuple("Container", "db (database)", Severity.SIGNIFICANT),
                tuple("Container connection", "orders → billing", Severity.SIGNIFICANT),
                tuple("Container connection", "orders → db", Severity.SIGNIFICANT));
        assertThat(ModelDiff.compare(deployed(after), deployed(before))).extracting(ModelChange::severity)
            .contains(Severity.BREAKING);
        assertThat(ModelDiff.compare(deployed(null), deployed(after))).as("saved by an older version").isEmpty();
    }

    private static ArchitectureModel apiTypes(ApiSchema... schemas) {
        return new ArchitectureModel("Shop", "1", List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
            List.of(schemas), null, null, null);
    }

    @Test
    void compare_withChangedApiType_ratesRemovedFieldsAndValuesAsBreaking() {
        ArchitectureModel before = apiTypes(
            new ApiSchema("Order", "a/Order.java", List.of(new Field("id", "Long", false, null), new Field("note", "String", true, null)), null),
            new ApiSchema("Status", "a/Status.java", null, List.of("OPEN", "CLOSED")));
        ArchitectureModel after = apiTypes(
            new ApiSchema("Order", "b/Order.java", List.of(new Field("id", "Long", false, null), new Field("tag", "String", true, null)), null),
            new ApiSchema("Status", "a/Status.java", null, List.of("OPEN", "DONE")));

        assertThat(ModelDiff.compare(before, after).toString())
            .contains("Order", "note", "tag", "removed value CLOSED", "added value DONE").doesNotContain("b/Order.java");
        assertThat(ModelDiff.compare(before, before)).isEmpty();
        assertThat(ModelDiff.compare(before, after)).allMatch(change -> change.severity() == Severity.BREAKING);
    }

    @Test
    void compare_withSeveralTypesOnOneTopic_ignoresTheirOrder() {
        List<Field> fields = List.of(new Field("id", "Long", false, null));
        MessageFlow created = new MessageFlow("a", null, "orders", "Created", null, "kafka");
        MessageFlow closed = new MessageFlow("a", null, "orders", "Closed", null, "kafka");

        assertThat(ModelDiff.compare(model("User", fields, "1", List.of(created, closed)),
            model("User", fields, "1", List.of(closed, created)))).isEmpty();
        assertThat(ModelDiff.compare(model("User", fields, "1", List.of(created, closed)),
            model("User", fields, "1", List.of(created)))).singleElement()
            .satisfies(change -> assertThat(change.toString()).contains("Closed, Created"));
    }
}
