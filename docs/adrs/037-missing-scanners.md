---
id: adr-037-missing-scanners
title: "ADR-037: Scanners That Are Still Missing"
description: Which technologies are not read yet, in which order they are added, and when one is done
tags:
  - adr
  - scanner
  - planning
---

# ADR-037: Scanners That Are Still Missing

| Property | Value |
|----------|-------|
| **Status** | Proposed |
| **Date** | 2027-01-02 |
| **Deciders** | Development Team |
| **Technical Story** | It should be clear what the result doesn't have, and what comes next |

---

## Context

No list of scanners is ever complete. A missing one is a problem when nobody notices it: the diagram looks finished, and a part of the system isn't there.

---

## Decision

Scanners are added in this order, by how much each one hides:

1. **Infrastructure**: Bicep and ARM, CloudFormation and SAM, CDK and Pulumi. See [ADR-032](032-infrastructure-as-code.md).
2. **Observability**: logs, metrics, traces, error reports and health checks for each service, from OpenTelemetry, Prometheus, Sentry and the settings of the platform.
3. **Endpoints**: tRPC, Fastify, Koa and Hono.
4. **Messages** in Go, TypeScript and PHP.
5. **Access**: which ports, networks and roles open a service or a database to others, from Terraform and Kubernetes.
6. **Languages**: Scala, Swift and Dart, when a system needs them.

A scanner is done when an open source system in `benchmark/` has known answers for it, and at least 80% of them are found. Until then, the front page of a
scan says that the files are not read.

---

## Consequences

### Positive

- Users know what to check by hand.
- The order follows what hides most, and not what is easiest.

### Negative

- The order is based on the systems that were tested. Other systems can need something else first.

---

## Alternatives Considered

- **Adding scanners when someone asks**: The gaps stay hidden until then.
- **Plugins outside this project**: Possible with the service loader, but the common technologies should work without setup.

---

## References

- [ADR-030: Routes and blind spots](030-routes-and-blind-spots.md)
- [ADR-031: Measure the result](031-measure-with-open-source-systems.md)
- [Writing a scanner](../extending.md)
