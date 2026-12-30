---
id: adr-026-rest-calls-as-message-flows
title: "ADR-026: REST Calls as Message Flows"
description: Derive webhooks, events and CRUD resources from REST endpoints and show unknown callers as external systems
tags:
  - adr
  - architecture
  - messaging
  - generators
---

# ADR-026: REST Calls as Message Flows

| Property | Value |
|----------|-------|
| **Status** | Accepted |
| **Date** | 2026-12-30 |
| **Deciders** | Development Team |
| **Technical Story** | [Issue #179](https://github.com/emilholmegaard/doc-architect/issues/179), [Issue #187](https://github.com/emilholmegaard/doc-architect/issues/187) |

---

## Context

Services often send events over HTTP, for example webhooks. They were only visible as endpoints, next to ordinary requests,
while Kafka and RabbitMQ messages had their own diagram. The code of the receiver doesn't say who the caller is.

---

## Decision

- `rest-event-flow` runs after the API scanners and derives flows from their endpoints. It reads no files.
- The flows are `MessageFlow` records. The `broker` is `rest-event` for events and `restful-crud` for resources that can be
  both read and changed.
- An endpoint receives events if its path or the type of its request says so, or if the type of its response ends with
  `Event` or `Webhook`. Many endpoints return a `Message`, so that name only counts for requests.
- An event without a known publisher has no publisher in the model. Generators show an external system instead, and name it
  after the path if possible.
- Generators that show these flows have settings for them. See [REST Calls in Diagrams](../rest-flows.md).

---

## Alternatives Considered

- **A separate record for REST flows:** Diagrams, catalogs and `diff` would need to handle two kinds of flows.
- **External systems as components in the model:** The names are guesses, and a guess that changes would look like an
  architecture change.

---

## Consequences

- Events and messages are in the same diagram, with different lines.
- The rules use names, so some flows are missed and some endpoints are wrongly seen as events.
- Tools that read the model must look at `broker` to tell messages from HTTP calls.
