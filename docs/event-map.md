---
title: Events Between Services
description: See which services exchange which events, find topics with one side, and export AsyncAPI
tags:
  - messaging
  - kafka
  - rabbitmq
  - asyncapi
---

# Events Between Services

Services that communicate through events are only connected by the name of a topic, a queue or an event type. DocArchitect matches
both sides, across services, languages and repositories.

`messaging/message-flow.md` starts with a diagram of the services and their events. `messaging/message-catalog.md` lists them:

| Event | Broker | Message | Sent by | Received by |
|---|---|---|---|---|
| orders | kafka | Order | order-service (OrderController) | payment-service (PaymentApp), stock-service (StockApp) |

Three more tables show events that couldn't be matched:

| Table | Meaning |
|---|---|
| No Receiver Found | Nothing in the scanned code receives the event |
| No Sender Found | Nothing in the scanned code sends the event |
| Name Not Known | The name is only known when the system runs, for example `${topic}` |

An event with one side isn't always a mistake. The other side can be in a system that you didn't scan. It is worth a look if both
sides should be there, because a misspelled topic shows up as one event in each of the first two tables.

## Several repositories

Put a checkout of each repository in one directory, and scan that directory. The container diagram groups the services by repository,
and a second diagram shows which repositories need each other, and which databases and brokers they share.

A directory counts as a repository if it has a `.git` directory. Without one, or to use other names, list them in a `docarchitect.yaml`:

```yaml
repositories:
  - name: orders
    path: orders-repo
  - name: payments
    path: payments-repo
```

Then scan the directory:

```bash
docker run --rm -v "${PWD}:/workspace" ghcr.io/emilholmegaard/doc-architect:latest scan
```

A service is the closest directory with a build file, such as `pom.xml`, `package.json` or a `.csproj` file. Without one, it is the
repository.

## What is found

| Technology | Senders | Receivers |
|---|---|---|
| Spring Kafka | `KafkaTemplate.send`, `@SendTo` | `@KafkaListener` |
| Micronaut Kafka | `@KafkaClient` with `@Topic` | `@KafkaListener` with `@Topic` |
| Kafka clients for Java | `KafkaProducer.send` | `KafkaConsumer.subscribe` |
| Kafka Streams | `to`, `through` | `stream`, `table` |
| Spring RabbitMQ | `RabbitTemplate`, `AmqpTemplate` | `@RabbitListener` |
| Confluent Kafka, Streamiz (.NET) | `ProduceAsync`, `To` | `Consume`, `Stream` |
| MassTransit | Code that creates or publishes the event | `IConsumer<T>` |
| NServiceBus, Rebus | Code that creates or publishes the event | `IHandleMessages<T>` |
| .NET integration events | Code that creates the event | `IIntegrationEventHandler<T>` |
| Faust, Celery, Sidekiq | Sends and task calls | Agents, tasks and workers |

In Java, the name of a topic can be in a constant, in the module's `application` file, or in a `@ConfigurationProperties` class.

Not found yet:

- Messages in Go, JavaScript and PHP, and in Python without Faust or Celery
- Topics behind channels, as in Spring Cloud Stream and Quarkus
- Settings from a config server or from environment variables
- Event buses that a project has written itself, unless they use one of the interfaces above

## AsyncAPI

[AsyncAPI](https://www.asyncapi.com) is to messages what OpenAPI is to REST. Enable the export in `docarchitect.yaml`:

```yaml
output:
  asyncapi:
    enabled: true
    path: asyncapi   # directory, relative to the output directory
```

Each service gets one AsyncAPI 3.0 document, such as `asyncapi/order-service.yaml`, with what it sends and receives. Payloads have
the fields of the message type for Java, C# and Python. Other types only have a name. A channel without a known name has the
address `null`.

## Changes

[The architecture guard](architecture-guard.md) reports removed senders, receivers and message fields as breaking changes, and new
ones as significant. AI assistants get the same map from [the MCP server](ai-assistants.md).
