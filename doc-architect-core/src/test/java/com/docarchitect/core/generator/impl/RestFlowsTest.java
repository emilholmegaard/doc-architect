package com.docarchitect.core.generator.impl;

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
            .contains("System_Ext(external_Stripe_Webhook, \"Stripe Webhook\")");
    }

    @Test
    void messageCatalog_separatesKindsOfFlows() {
        assertThat(new MarkdownGenerator().generate(MODEL, DiagramType.MESSAGE_FLOW, GeneratorConfig.defaults()).content())
            .containsSubsequence("## Asynchronous Messages", "### payments", "## REST Events", "Stripe Webhook",
                "## RESTful CRUD Resources");
    }
}
