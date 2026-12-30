---
id: adr-010
title: "ADR-010: Event Map Between Services"
description: Match the senders and receivers of events across services and repositories, and export them as AsyncAPI
tags:
  - adr
  - architecture
  - integration
  - event-driven
  - messaging
---

# ADR-010: Event Map Between Services

| Property | Value |
|----------|-------|
| **Status** | Accepted |
| **Date** | 2026-12-30 |
| **Deciders** | Development Team |
| **Technical Story** | Show how services are connected through events |
| **Supersedes** | N/A |
| **Superseded by** | N/A |

This ADR was reserved in 2024 as "Event-Driven Architecture for System Integration", but had no content. It now records what
DocArchitect does for systems that are integrated through events. DocArchitect itself is a local tool and sends no events.

---

## Context

Services that communicate through events don't call each other. The connection is only the name of a topic, a queue or an event
type, so it is in no build file and no import. A renamed topic breaks the system, but each service still compiles.

Scanners found single senders and receivers, but nothing connected them:

- A flow had a class name, but not the service or the file.
- Kafka senders were only found if the variable was called `kafkaTemplate`. A topic in a constant or a setting kept the name of
  the constant.
- Micronaut and .NET event buses, such as MassTransit, weren't supported.

---

## Decision

- **Origins.** Every message flow records the file and the service of each side. A service is the closest directory with a
  build file, or else the scanned repository. It has the name of its component.
- **Matching.** `EventMap` matches senders and receivers with the same name on the same kind of broker, across all scanned
  directories. All libraries for Kafka count as one broker. Kafka and RabbitMQ are never matched with each other.
- **Honest gaps.** Events with one side are listed as "No receiver found" or "No sender found", and not as errors, because the
  other side can be outside the scanned code. A name that is only known at runtime is written as `${expression}` and is never
  matched, not even with the same expression in another service.
- **Names.** Java scanners follow constants, Spring placeholders and `@ConfigurationProperties` to the name of the topic. For
  RabbitMQ, listeners are connected to the exchange that their queue is bound to.
- **One result for all outputs.** The diagram, the catalog, the MCP server and the AsyncAPI export use the same `EventMap`.
- **AsyncAPI.** One AsyncAPI 3.0 document for each service, because a document describes what one application sends and
  receives. The export is off by default, like OpenAPI.

---

## Rationale

The map is made from the model and not by the scanners. A scanner sees one language, while an event often connects two.
Saved models can be used too, without a new scan.

---

## Alternatives Considered

- **Read the topics from the broker.** This shows what is really used, but needs access to a running system. DocArchitect only
  reads source code.
- **One AsyncAPI document for the whole system.** It would be simpler to find, but `send` and `receive` have no meaning without
  an application.
- **Report events with one side as breaking changes.** Too many false alarms, because other systems are usually not scanned.
  Removing a sender or receiver is still a breaking change in [the comparison](../architecture-guard.md).

---

## Consequences

**Positive**

- The connections between services are visible, also if the services are in different repositories.
- Misspelled and forgotten topics can be found.
- Changes in the fields of a message are found in the same way as changes in an API.

**Negative**

- More flows are found than before. A comparison with a baseline from an older version reports them as added once.
- Event buses that a project has written itself are only found if they use the known handler interfaces.
- The code that creates a .NET event counts as its sender. That is almost always right, but it is an assumption.

---

## References

- [Events Between Services](../event-map.md)
- [AsyncAPI 3.0](https://www.asyncapi.com/docs/reference/specification/v3.0.0)
