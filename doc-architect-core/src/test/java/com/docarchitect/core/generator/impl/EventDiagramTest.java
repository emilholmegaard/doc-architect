package com.docarchitect.core.generator.impl;

import com.docarchitect.core.model.MessageFlow;
import com.docarchitect.core.model.MessageFlow.Origin;
import com.docarchitect.core.util.EventMap;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class EventDiagramTest {

    private static MessageFlow sent(String service, String topic) {
        return new MessageFlow(service + ".Sender", null, topic, "List<Order>", null, "kafka", new Origin(service, "a"), null);
    }

    private static MessageFlow received(String service, String topic) {
        return new MessageFlow(null, service + ".Receiver", topic, null, null, "kafka", null, new Origin(service, "b"));
    }

    @Test
    void create_showsBothSidesAndMarksSingleOnes() {
        EventMap map = EventMap.create(List.of(sent("orders", "paid"), received("mail", "paid"), sent("orders", "lost"),
            received("mail", "typo|"), sent("orders", "${name}")), List.of());

        assertThat(EventDiagram.diagram(map)).contains("s1[\"orders\"]", "e1{{\"paid\"}}\n  s1 --> e1\n  e1 --> s0", "\"lost\"}}:::single",
            "dashed border").doesNotContain("${name}");
        assertThat(EventDiagram.tables(map)).contains("| paid | kafka | Order | orders (Sender) | mail (Receiver) |",
            "### No Receiver Found", "### No Sender Found", "typo\\|", "### Name Not Known");
    }

    @Test
    void diagram_withManyEvents_connectsServices() {
        EventMap map = EventMap.create(IntStream.range(100, 150).boxed()
            .flatMap(i -> Stream.of(sent("orders", "t" + i), received("mail", "t" + i))).toList(), List.of());

        assertThat(EventDiagram.diagram(map)).contains("s1 -->|\"t100, t101, t102 and 47 more\"| s0").doesNotContain("{{");
    }

    @Test
    void create_withoutEventsBetweenServices_hasNoDiagram() {
        EventMap single = EventMap.create(List.of(sent("orders", "paid")), List.of());

        assertThat(EventDiagram.diagram(single)).isEmpty();
        assertThat(EventDiagram.tables(EventMap.create(List.of(), List.of()))).isEmpty();
    }
}
