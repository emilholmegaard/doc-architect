---
id: rest-flows
title: REST Calls in Diagrams
description: How webhooks, REST events and CRUD resources are shown, and the settings for them
tags:
  - generators
  - messaging
  - configuration
---

# REST Calls in Diagrams

The `rest-event-flow` scanner finds two kinds of flows in the REST endpoints:

| `broker` in the model | Meaning | Example |
|-----------------------|---------|---------|
| `rest-event` | An endpoint that receives events | `POST /webhooks/stripe` |
| `restful-crud` | A resource that can be both read and changed | `GET` and `PUT /orders/{id}` |

They are shown together with asynchronous messages, such as Kafka topics:

```mermaid
graph TB
  external_Stripe_Webhook(["Stripe Webhook"]):::external
  pay["Payments"]
  external_Stripe_Webhook -.->|"REST event: POST /webhooks/stripe"| pay
  pay -.->|"CRUD: GET, POST /orders"| pay
  classDef external fill:#cccccc,stroke:#666666,color:#000000
```

The caller of an event endpoint isn't in the code, so it is shown as an external system. Its name comes from the path if possible.
The container diagram shows these callers too.

## Settings

```yaml
generators:
  mermaid:
    externalNodes:
      enabled: true                   # false hides calls from unknown callers
      defaultName: "External System"  # when the path gives no name
      nameFromPath: true              # false uses defaultName for all callers
    restEventFlows:
      enabled: true
      style: dashed                   # solid, dashed, dotted or thick
      includeHttpMethod: true
    crudPatterns:
      enabled: true
      style: dotted
      showSelfLoops: true             # false hides resources without a known caller
  markdown:
    externalNodes: {enabled: true}    # same settings as for mermaid
    restEventFlows: {enabled: true}
    crudPatterns: {enabled: true, showSelfLoops: true}
```

Mermaid draws `dashed` and `dotted` the same way.

`scan` uses these settings. `generate` uses `docarchitect.yaml` in the current directory, or the file given with `--config`.

## Links to the API catalog

The message flow catalog lists the endpoints behind each REST flow and links to them in the API catalog.
The links are left out if you generate only the message flows.

## Sokrates

The Sokrates output has a `communication` section with the number of asynchronous flows, REST event flows, CRUD resources,
different external callers, REST endpoints and event endpoints, and the share of the REST endpoints that receive events.
