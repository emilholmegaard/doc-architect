package com.docarchitect.core.scanner.impl.dotnet;

import com.docarchitect.core.model.MessageFlow;
import com.docarchitect.core.scanner.ScannerTestBase;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class EventBusScannerTest extends ScannerTestBase {

    private final EventBusScanner scanner = new EventBusScanner();

    @Test
    void scan_matchesHandlersWithCodeThatCreatesTheEvent() throws IOException {
        createFile("Orders/OrderPaid.cs", """
            namespace Orders;
            public record OrderPaid(int Id) : IntegrationEvent { public static OrderPaid Of(int id) => new OrderPaid(id); }
            public record OrderLostIntegrationEvent(int Id) : IntegrationEvent;
            """);
        createFile("Orders/Checkout.cs", """
            namespace Orders;
            public class Checkout(IEventBus bus) {
                // new OrderPaid(0)
                public Task Pay() => bus.PublishAsync(new OrderPaid(1));
                public Task Lose() => bus.PublishAsync(new OrderLostIntegrationEvent(1));
                public object Other() => new Receipt(1);
            }
            """);
        createFile("Mail/Handlers.cs", """
            namespace Mail {
                public class OrderPaidHandler(ILogger<OrderPaidHandler> logger) : IIntegrationEventHandler<OrderPaid> {}
                public abstract class HandlerBase<TEvent> : IIntegrationEventHandler<TEvent> {}
            }
            """);

        assertThat(scanner.scan(context).messageFlows())
            .extracting(MessageFlow::publisherComponentId, MessageFlow::subscriberComponentId, MessageFlow::topic, MessageFlow::broker)
            .containsExactlyInAnyOrder(tuple(null, "Mail.OrderPaidHandler", "OrderPaid", "event-bus"),
                tuple("Orders.Checkout", null, "OrderPaid", "event-bus"),
                tuple("Orders.Checkout", null, "OrderLostIntegrationEvent", "event-bus"));
    }

    @Test
    void scan_knowsMassTransitAndNServiceBusButNotKafka() throws IOException {
        createFile("A.cs", """
            using MassTransit;
            public class SubmitConsumer : IConsumer<Contracts.SubmitOrder>, IConsumer<Batch<Audit>> {}
            public class ShipHandler : IHandleMessages<Ship> {}
            public class KafkaReader { IConsumer<string, Order> consumer; }
            """);
        createFile("B.cs", "class Api { void Post() { endpoint.Publish<SubmitOrder>(new { Id = 1 }); } }");

        assertThat(scanner.scan(context).messageFlows())
            .extracting(MessageFlow::publisherComponentId, MessageFlow::topic, MessageFlow::broker)
            .containsExactlyInAnyOrder(tuple(null, "SubmitOrder", "masstransit"), tuple(null, "Audit", "masstransit"),
                tuple(null, "Ship", "nservicebus"), tuple("Api", "SubmitOrder", "masstransit"));
    }
}
