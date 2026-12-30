package com.docarchitect.core.util;

import com.docarchitect.core.model.MessageFlow;
import com.docarchitect.core.model.MessageFlow.Origin;
import com.docarchitect.core.util.EventMap.Event;
import com.docarchitect.core.util.EventMap.Participant;
import com.docarchitect.core.util.EventMap.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class EventMapTest {

    static MessageFlow sent(String service, String topic, String type, String broker) {
        return new MessageFlow("shop.Sender", null, topic, type, null, broker, new Origin(service, service + "/Sender.java"), null);
    }

    static MessageFlow received(String service, String topic, String type, String broker) {
        return new MessageFlow(null, "shop.Receiver", topic, type, null, broker, null, new Origin(service, service + "/Receiver.java"));
    }

    @Test
    void create_matchesServicesByTopicAndBroker() {
        EventMap map = EventMap.create(List.of(sent("orders", "paid", "Order", "kafka"),
            received("mail", "paid", "KStream<?,?>", "kafka-streams"), received("stock", "paid", "ConsumerRecord<String, Order>", "faust"),
            received("audit", "paid", "Order", "rabbitmq"), sent("orders", "lost", null, "kafka")), List.of());

        assertThat(map.events()).extracting(Event::name, Event::broker, Event::status).containsExactly(
            tuple("lost", "kafka", Status.NO_RECEIVER), tuple("paid", "kafka", Status.MATCHED), tuple("paid", "rabbitmq", Status.NO_SENDER));
        Event paid = map.events(Status.MATCHED).getFirst();
        assertThat(paid.messageTypes()).containsExactly("Order");
        assertThat(paid.senders()).containsExactly(new Participant("orders", List.of("Sender"), List.of("orders/Sender.java")));
        assertThat(paid.receivers()).extracting(Participant::service).containsExactly("mail", "stock");
        assertThat(map.services()).containsExactly("audit", "mail", "orders", "stock");
    }

    @Test
    void create_doesNotMatchUnknownNamesOrCountSchemasAndEndpoints() {
        EventMap map = EventMap.create(List.of(sent("a", "${topic}", null, "kafka"), received("b", "${topic}", null, "kafka"),
            new MessageFlow("schema", null, "Paid", "shop.Paid", "shop.Paid", "kafka"),
            new MessageFlow(null, "api", "/hook", null, null, "rest-event")), List.of());

        assertThat(map.events()).hasSize(2).allMatch(event -> event.status() == Status.UNKNOWN_NAME);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "null", value = {
        "Order|Order", "Message<Order>|Order", "List<ConsumerRecord<String, Order>>|Order", "Object|null", "Message|null",
        "KTable<?,?>|null", "null|null", "Page<Order>|Page<Order>"})
    void messageType_removesEnvelope(String type, String expected) {
        assertThat(EventMap.messageType(type)).isEqualTo(expected);
    }
}
