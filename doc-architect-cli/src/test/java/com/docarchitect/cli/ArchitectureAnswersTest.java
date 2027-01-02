package com.docarchitect.cli;

import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.ApiType;
import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Dependency;
import com.docarchitect.core.model.MessageFlow;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.model.RelationshipType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class ArchitectureAnswersTest {

    private static final List<ApiEndpoint> ENDPOINTS = List.of(
        new ApiEndpoint("o", ApiType.REST, "/orders", "POST", null, "Order", "OrderId", "Bearer"),
        new ApiEndpoint("p", ApiType.GRAPHQL_QUERY, "payments", null, null, null, null, null));

    private final ArchitectureAnswers answers = new ArchitectureAnswers(model(ENDPOINTS));

    private static ArchitectureModel model(List<ApiEndpoint> endpoints) {
        return new ArchitectureModel("shop", "1.0", List.of(),
            List.of(new Component("o", "order-service", ComponentType.SERVICE, null, "Spring", "orders", null),
                new Component("p", "payment-service", ComponentType.SERVICE, null, null, null, null)),
            List.of(new Dependency("o", "org.springframework", "spring-web", "6.0", null, true),
                new Dependency("p", "org.springframework", "spring-web", null, null, true)),
            List.of(new Relationship("o", "p", RelationshipType.CALLS, null, null),
                new Relationship("o:shop.api", "o:shop.data", RelationshipType.DEPENDS_ON, null, null)),
            endpoints,
            List.of(new MessageFlow("o", null, "order-created", "OrderCreated", null, "kafka")),
            List.of(new DataEntity("o", "orders", "table",
                List.of(new DataEntity.Field("id", "BIGINT", false, null),
                    new DataEntity.Field("note", "TEXT", true, null)), "id", null)),
            List.of(), null, null, null);
    }

    @Test
    void overview_showsComponentsAndDependencies() {
        assertThat(answers.overview())
            .contains("# shop", "2 components", "- order-service (Spring, orders)", "- payment-service\n",
                "- order-service → payment-service", "- o:shop.api → shop.data",
                "- org.springframework:spring-web (used by 2)");
    }

    @Test
    void overview_ofEmptyModel_explainsWhatToCheck() {
        ArchitectureModel empty = new ArchitectureModel("x", null, null, null, null, null, null, null, null, null, null, null, null);
        assertThat(new ArchitectureAnswers(empty).overview()).contains("Nothing was found");
    }

    @Test
    void dependencies_findsComponentsPackagesAndLibraries() {
        assertThat(answers.dependencies("ORDER-service"))
            .contains("# order-service (Spring, orders)", "## Uses (1)", "- payment-service (calls)",
                "- org.springframework:spring-web 6.0")
            .doesNotContain("Used by");
        assertThat(answers.dependencies("payment")).contains("## Used by (1)", "- order-service (calls)");
        assertThat(answers.dependencies("shop.data")).contains("# o:shop.data", "- o:shop.api (depends on)");
        assertThat(answers.dependencies("spring-web"))
            .contains("- order-service uses org.springframework:spring-web 6.0", "- payment-service uses");
        assertThat(answers.dependencies("service"))
            .contains("Several elements match", "- payment-service").doesNotContain("## Uses");
        assertThat(answers.dependencies("unknown")).startsWith("No component, package or library matches");
    }

    @Test
    void lists_describeElements() {
        assertThat(answers.endpoints(null, 10)).contains("## API endpoints (2)",
            "- POST /orders in order-service, request: Order, response: OrderId, authentication: Bearer",
            "- GRAPHQL_QUERY payments in payment-service");
        assertThat(answers.entities("", 10))
            .contains("- orders in order-service, key: id, fields: id BIGINT, note TEXT?");
        assertThat(answers.messageFlows(null, 10))
            .contains("- order-created (kafka), message: OrderCreated, sent by: order-service, NO RECEIVER FOUND");
    }

    @Test
    void lists_filterAndLimit() {
        assertThat(answers.endpoints("bearer", 10)).contains("(1)", "/orders").doesNotContain("payments");
        assertThat(answers.endpoints("nothing", 10)).isEqualTo("None of the 2 API endpoints match \"nothing\".\n");
        assertThat(new ArchitectureAnswers(model(List.of())).endpoints(null, 10)).isEqualTo("No API endpoints found.\n");

        List<ApiEndpoint> many = IntStream.range(0, 12)
            .mapToObj(i -> new ApiEndpoint("o", ApiType.REST, "/p" + i, "GET", null, null, null, null)).toList();
        assertThat(new ArchitectureAnswers(model(many)).endpoints(null, 10)).contains("(12)", "- … and 2 more");
    }

    @Test
    void shorten_cutsAtTheEndOfALine() {
        String text = "0123456789\n".repeat(5_000);
        assertThat(McpCommand.shorten("short")).isEqualTo("short");
        assertThat(McpCommand.shorten(text)).hasSizeLessThan(40_100)
            .contains("0123456789\n\nThe rest is left out");
    }
}
