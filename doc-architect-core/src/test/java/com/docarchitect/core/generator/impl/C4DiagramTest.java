package com.docarchitect.core.generator.impl;

import com.docarchitect.core.generator.DiagramType;
import com.docarchitect.core.generator.GeneratorConfig;
import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.Deployment;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for {@link C4Diagram}.
 */
class C4DiagramTest {

    private static final Deployment DEPLOYMENT = new Deployment(List.of(
        new Component("web", "web", ComponentType.SERVICE, null, "React", "web", Map.of(Deployment.ENTRY_POINT, "true")),
        new Component("orders", "orders", ComponentType.SERVICE, null, "Spring Boot", "orders", Map.of()),
        new Component("db", "db", ComponentType.DATABASE, null, "PostgreSQL", null, Map.of()),
        new Component("redis", "Redis", ComponentType.CACHE, null, "Redis", null, Map.of()),
        new Component("kafka", "kafka", ComponentType.MESSAGE_BROKER, null, "Kafka", null, Map.of()),
        new Component("stripe", "Stripe", ComponentType.EXTERNAL, null, null, null, Map.of())),
        List.of(new Relationship("web", "orders", RelationshipType.CALLS, null, "HTTP"),
            new Relationship("orders", "db", RelationshipType.USES, null, null),
            new Relationship("orders", "kafka", RelationshipType.PUBLISHES, "3 events", "Kafka"),
            new Relationship("web", "kafka", RelationshipType.SUBSCRIBES, "1 event", "Kafka"),
            new Relationship("orders", "stripe", RelationshipType.CALLS, null, "HTTP")));

    private static String generate(DiagramType type, List<Component> components, List<Relationship> relationships) {
        ArchitectureModel model = new ArchitectureModel("Shop", "1", null, components, null, relationships, null, null, null,
            null, DEPLOYMENT, null, null);
        return new MermaidGenerator().generate(model, type, GeneratorConfig.defaults()).content();
    }

    @Test
    void containers_withSeveralRepositories_showsHowTheyAreConnected() {
        Map<String, String> first = Map.of(Deployment.REPOSITORY, "shop-web");
        Map<String, String> second = Map.of(Deployment.REPOSITORY, "shop-orders");
        Deployment deployment = new Deployment(List.of(
            new Component("web", "web", ComponentType.SERVICE, null, "React", "web", first),
            new Component("orders", "orders", ComponentType.SERVICE, null, "Go", "orders", second),
            new Component("db", "db", ComponentType.DATABASE, null, "PostgreSQL", null, Map.of()),
            new Component("redis", "redis", ComponentType.CACHE, null, "Redis", null, Map.of())),
            List.of(new Relationship("web", "orders", RelationshipType.CALLS, null, "HTTP"),
                new Relationship("web", "db", RelationshipType.USES, null, null),
                new Relationship("orders", "db", RelationshipType.USES, null, null),
                new Relationship("orders", "redis", RelationshipType.USES, null, null)));
        ArchitectureModel model = new ArchitectureModel("Shop", "1", null, List.of(), null, null, null, null, null,
            null, deployment, null, null);

        String diagram = new MermaidGenerator().generate(model, DiagramType.C4_CONTAINER, GeneratorConfig.defaults()).content();
        String repositories = diagram.substring(diagram.indexOf("## Repositories"));

        assertThat(diagram).contains("subgraph c_repo_shop_web[\"shop-web (repository)\"]");
        assertThat(repositories).contains("c_repo_shop_web --> c_repo_shop_orders", "c_repo_shop_web --> c_db", "c_repo_shop_orders --> c_db")
            .doesNotContain("c_redis");
    }

    private static Component part(String id, String name, String directory) {
        return new Component(id, name, ComponentType.SERVICE, null, "Spring", directory, Map.of("fullyQualifiedName", "shop." + name));
    }

    @Test
    void context_showsUserSystemAndExternalSystems() {
        assertThat(generate(DiagramType.C4_CONTEXT, List.of(), List.of()))
            .contains("user -->|Uses| system", "2 services, 1 database, 1 cache, 1 message broker",
                "c_stripe[\"<b>Stripe</b><br/>External system\"]:::external", "system -->|HTTP| c_stripe")
            .doesNotContain("c_orders");
    }

    @Test
    void containers_showsWhatRunsAndHowItIsConnected() {
        assertThat(generate(DiagramType.C4_CONTAINER, List.of(), List.of()))
            .contains("user --> c_web", "c_web -->|HTTP| c_orders", "c_orders --> c_db", "c_orders -.->|3 events| c_kafka",
                "c_kafka -.->|1 event| c_web", "c_db[(\"<b>db</b><br/>PostgreSQL\")]:::store", "c_redis[(\"<b>Redis</b>\")]:::store",
                "Dashed arrows are messages.");
    }

    @Test
    void components_showsThePartsOfEachContainer() {
        List<Component> components = List.of(
            new Component("p", "orders", ComponentType.SERVICE, null, "Java", "orders", Map.of()),
            new Component("lib", "common", ComponentType.LIBRARY, null, "Java", "common", Map.of()),
            part("a", "OrderController", "orders/src"), part("b", "OrderService", "orders/src"), part("c", "Other", "tools"));

        assertThat(generate(DiagramType.C4_COMPONENT, components, List.of(
            new Relationship("a", "b", RelationshipType.DEPENDS_ON, null, null),
            new Relationship("p", "lib", RelationshipType.DEPENDS_ON, null, null))))
            .contains("## orders", "<b>OrderController</b><br/>Component: Spring", "c1 --> c2", "own --> c3", "<b>common</b>")
            .doesNotContain("## web", "Other");
    }

    @Test
    void components_withManyParts_saysHowManyAreShown() {
        List<Component> components = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            components.add(part("c" + i, "Class" + i, "orders"));
        }

        assertThat(generate(DiagramType.C4_COMPONENT, components, List.of())).contains("The diagram shows 40 of 50 parts.");
        assertThat(generate(DiagramType.C4_COMPONENT, List.of(), List.of())).contains("No parts inside the services were found.");
    }

    @Test
    void components_withManyParts_showsDirectories() {
        List<Component> components = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            components.add(part("c" + i, "Controller" + i, "orders/app/Http/Controllers"));
            components.add(part("m" + i, "Model" + i, i == 0 ? "orders/app" : "orders/app/Models"));
        }

        assertThat(generate(DiagramType.C4_COMPONENT, components, List.of(
            new Relationship("c1", "m1", RelationshipType.DEPENDS_ON, null, null),
            new Relationship("c2", "m2", RelationshipType.DEPENDS_ON, null, null),
            new Relationship("m2", "m3", RelationshipType.DEPENDS_ON, null, null))))
            .contains("<b>Other parts</b><br/>1 part\"", "<b>Http/Controllers</b><br/>60 parts", "<b>Models</b><br/>59 parts", "g1 --> g2",
                "The 120 parts are grouped by directory in `orders/app`.")
            .doesNotContain("Controller1<", "g2 --> g2");
    }

    @Test
    void diagrams_withManyExternalSystems_groupThem() {
        List<Component> containers = new ArrayList<>(DEPLOYMENT.containers());
        List<Relationship> relationships = new ArrayList<>(DEPLOYMENT.relationships());
        for (int i = 0; i < 9; i++) {
            containers.add(new Component("x" + i, "x" + i, ComponentType.EXTERNAL, null, null, null, Map.of()));
            relationships.add(new Relationship("web", "x" + i, RelationshipType.USES, null, null));
        }
        ArchitectureModel model = new ArchitectureModel("Shop", "1", null, null, null, null, null, null, null, null,
            new Deployment(containers, relationships), null, null);

        assertThat(new MermaidGenerator().generate(model, DiagramType.C4_CONTAINER, GeneratorConfig.defaults()).content())
            .contains("subgraph systems_c_web[\"External systems of web\"]", "c_x3 ~~~ c_x4", "c_x5 ~~~ c_x6", "c_web --> systems_c_web",
                "c_orders -->|HTTP| c_stripe")
            .doesNotContain("c_x4 ~~~ c_x5", "c_web --> c_x1");
        assertThat(new MermaidGenerator().generate(model, DiagramType.C4_CONTEXT, GeneratorConfig.defaults()).content())
            .contains("system -->|Uses| systems").doesNotContain("system -->|Uses| c_x1");
    }

    @Test
    void components_withCircularDependencies_highlightsThem() {
        List<Component> few = List.of(part("a", "A", "orders/src"), part("b", "B", "orders/src"), part("c", "C", "orders/src"));
        List<Relationship> relationships = List.of(new Relationship("b", "c", RelationshipType.DEPENDS_ON, null, null),
            new Relationship("a", "b", RelationshipType.DEPENDS_ON, null, null), new Relationship("b", "a", RelationshipType.USES, null, null),
            new Relationship("a", "b", RelationshipType.USES, null, null));
        assertThat(generate(DiagramType.C4_COMPONENT, few, relationships))
            .contains("c1 --> c2", "c0 <==>|2 / 1| c1", "linkStyle 1 stroke:#d62728", "Red arrows connect parts")
            .doesNotContain("c1 --> c0", "c0 --> c1");
        assertThat(generate(DiagramType.C4_COMPONENT, few, relationships.subList(0, 2))).doesNotContain("linkStyle", "Red arrows");

        List<Component> many = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            many.add(part("j" + i, "Job" + i, "orders/app/Jobs"));
            many.add(part("m" + i, "Model" + i, "orders/app/Models"));
        }
        assertThat(generate(DiagramType.C4_COMPONENT, many, List.of(
            new Relationship("j1", "m1", RelationshipType.DEPENDS_ON, null, null),
            new Relationship("j2", "m2", RelationshipType.DEPENDS_ON, null, null),
            new Relationship("m3", "j3", RelationshipType.DEPENDS_ON, null, null))))
            .contains("g0 <==>|2 / 1| g1", "linkStyle 0 ", "Red arrows connect directories", "package-dependencies.md");
    }

    @Test
    void context_withCallers_showsThemApart() {
        List<Component> containers = new ArrayList<>(List.of(new Component("pay", "pay", ComponentType.SERVICE, null, null, ".", Map.of()),
            new Component("whatsapp", "WhatsApp", ComponentType.EXTERNAL, null, null, null, Map.of())));
        List<Relationship> relationships = new ArrayList<>(List.of(new Relationship("whatsapp", "pay", RelationshipType.CALLS, "webhooks", "HTTP")));
        String few = context(containers, relationships);
        assertThat(few).contains("c_whatsapp -->|webhooks| system").doesNotContain("system -->|HTTP| c_whatsapp", "system -->|Uses| c_whatsapp");

        for (int i = 0; i < 9; i++) {
            containers.add(new Component("e" + i, "E" + i, ComponentType.EXTERNAL, null, null, null, Map.of()));
            relationships.add(new Relationship("pay", "e" + i, RelationshipType.CALLS, null, "HTTP"));
        }
        assertThat(context(containers, relationships)).contains("callers <-->|Webhooks and sign-in| system", "system -->|Uses| systems");
    }

    private static String context(List<Component> containers, List<Relationship> relationships) {
        ArchitectureModel model = new ArchitectureModel("Shop", "1", null, List.of(), null, null, null, null, null,
            null, new Deployment(containers, relationships), null, null);
        return new MermaidGenerator().generate(model, DiagramType.C4_CONTEXT, GeneratorConfig.defaults()).content();
    }
}
