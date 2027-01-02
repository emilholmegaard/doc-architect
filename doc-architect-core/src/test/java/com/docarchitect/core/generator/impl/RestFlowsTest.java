package com.docarchitect.core.generator.impl;

import java.util.Map;
import com.docarchitect.core.generator.DiagramGenerator;
import com.docarchitect.core.model.ApiType;
import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.generator.DiagramType;
import com.docarchitect.core.generator.GeneratorConfig;
import com.docarchitect.core.model.ArchitectureModel;
import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.MessageFlow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RestFlowsTest {

    private static final ArchitectureModel MODEL = new ArchitectureModel("Shop", "1", List.of(),
        List.of(new Component("pay", "Payments", ComponentType.SERVICE, null, null, null, null)),
        List.of(), List.of(), List.of(),
        List.of(
            new MessageFlow(null, "pay", "/webhooks/stripe", "Event", null, "rest-event"),
            new MessageFlow("pay", "pay", "/orders", "OrderEvent", null, "restful-crud"),
            new MessageFlow("pay", null, "payments", "Payment", null, "kafka")),
        List.of(), null, null);

    @ParameterizedTest
    @CsvSource({
        "/webhooks/stripe, Stripe Webhook",
        "/github/webhook, Github Webhook",
        "/api/webhooks, External Webhook Caller",
        "/v1/events, External Event Publisher",
        "/notify, External System"
    })
    void externalCallerName_describesCaller(String path, String expected) {
        assertThat(RestFlows.externalCallerName(new MessageFlow(null, "a", path, null, null, "rest-event"))).isEqualTo(expected);
    }

    @Test
    void messageFlowDiagram_showsExternalCallersAndLegend() {
        String diagram = new MermaidGenerator().generate(MODEL, DiagramType.MESSAGE_FLOW, GeneratorConfig.defaults()).content();

        assertThat(diagram)
            .contains("external_Stripe_Webhook([\"Stripe Webhook\"]):::external")
            .contains("external_Stripe_Webhook -.->|\"REST event: /webhooks/stripe\"| pay")
            .contains("pay -.->|\"CRUD: /orders\"| pay")
            .contains("Dashed lines are HTTP calls");
    }

    @Test
    void containerDiagram_showsExternalCallers() {
        assertThat(new MermaidGenerator().generate(MODEL, DiagramType.C4_CONTAINER, GeneratorConfig.defaults()).content())
            .contains("external_Stripe_Webhook[\"<b>Stripe Webhook</b><br/>External system\"]:::external",
                "external_Stripe_Webhook -->|HTTP| c_pay");
    }

    @Test
    void messageCatalog_separatesKindsOfFlows() {
        assertThat(new MarkdownGenerator().generate(MODEL, DiagramType.MESSAGE_FLOW, GeneratorConfig.defaults()).content())
            .containsSubsequence("## Asynchronous Messages", "### payments", "## REST Events", "Stripe Webhook",
                "## RESTful CRUD Resources");
    }

    private static final ArchitectureModel WITH_ENDPOINTS = new ArchitectureModel("Shop", "1", List.of(), MODEL.components(),
        List.of(), List.of(), List.of(
            new ApiEndpoint("pay", ApiType.REST, "/webhooks/stripe", "POST", null, null, null, null),
            new ApiEndpoint("pay", ApiType.REST, "/orders", "GET", null, null, null, null),
            new ApiEndpoint("pay", ApiType.REST, "/orders/{id}", "DELETE", null, null, null, null),
            new ApiEndpoint("pay", ApiType.REST, "/ordersummary", "PUT", null, null, null, null)),
        MODEL.messageFlows(), List.of(), null, null);

    private static String generate(DiagramGenerator generator, DiagramType type, Map<String, Object> settings) {
        return generator.generate(WITH_ENDPOINTS, type, new GeneratorConfig(null, true, 1, settings)).content();
    }

    @Test
    void messageFlowDiagram_showsHttpMethods() {
        assertThat(generate(new MermaidGenerator(), DiagramType.MESSAGE_FLOW, Map.of()))
            .contains("|\"REST event: POST /webhooks/stripe\"|", "|\"CRUD: DELETE, GET /orders\"|");
    }

    @Test
    void messageFlowDiagram_followsSettings() {
        assertThat(generate(new MermaidGenerator(), DiagramType.MESSAGE_FLOW, Map.of(
            "externalNodes", Map.of("nameFromPath", false, "defaultName", "Partner"),
            "restEventFlows", Map.of("style", "thick", "includeHttpMethod", false))))
            .contains("external_Partner ==>|\"REST event: /webhooks/stripe\"| pay", "Thick lines are REST events. Dashed lines are CRUD");
        assertThat(generate(new MermaidGenerator(), DiagramType.MESSAGE_FLOW, Map.of(
            "externalNodes", Map.of("enabled", false), "crudPatterns", Map.of("showSelfLoops", false))))
            .doesNotContain("Stripe", "CRUD", "classDef").contains("payments");
        assertThat(generate(new MermaidGenerator(), DiagramType.C4_CONTAINER, Map.of("externalNodes", Map.of("enabled", false))))
            .doesNotContain("Stripe");
    }

    @Test
    void messageCatalog_linksToEndpoints() {
        String flows = generate(new MarkdownGenerator(), DiagramType.MESSAGE_FLOW, Map.of("apiCatalogPath", "../api/api-catalog.md"));
        String catalog = generate(new MarkdownGenerator(), DiagramType.API_CATALOG, Map.of());

        assertThat(flows).contains(
            "**Endpoints:** [`POST /webhooks/stripe`](../api/api-catalog.md#endpoint-pay-post-webhooks-stripe)", "endpoint-pay-delete-orders-id");
        assertThat(catalog).contains("<a id=\"endpoint-pay-post-webhooks-stripe\"></a>", "<a id=\"endpoint-pay-delete-orders-id\"></a>");
        assertThat(generate(new MarkdownGenerator(), DiagramType.MESSAGE_FLOW, Map.of("crudPatterns", Map.of("enabled", false))))
            .contains("**Endpoints:** `POST /webhooks/stripe`").doesNotContain("CRUD");
    }

    @Test
    void sokrates_countsCommunication() {
        assertThat(generate(new SokratesGenerator(), DiagramType.C4_COMPONENT, Map.of()).replaceAll("\\s", ""))
            .contains("\"communication\":{\"asynchronousMessageFlows\":1,\"restEventFlows\":1,\"restCrudResources\":1,"
                + "\"externalCallers\":1,\"restEndpoints\":4,\"eventEndpoints\":1,\"eventEndpointPercentage\":25}");
    }
}
