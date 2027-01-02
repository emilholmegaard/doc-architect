---
id: adr-029-deployment-model
title: "ADR-029: Find What Runs, Independent of Technology"
description: Scanners report services in a common form, and one place connects them across technologies for the C4 diagrams
tags:
  - adr
  - architecture
  - c4-model
  - scanner
  - deployment
---

# ADR-029: Find What Runs, Independent of Technology

| Property | Value |
|----------|-------|
| **Status** | Accepted |
| **Date** | 2027-01-02 |
| **Deciders** | Development Team |
| **Technical Story** | Rebuild of the C4 diagrams from [ADR-009](009-use-c4-model.md) |

---

## Context

The C4 diagrams showed every module and class as a box. Databases, queues and external systems were missing, and many
projects had no arrows. Two things were missing in the model: what runs, and how the parts are connected.

Many systems use several technologies. A .NET service can call a Java service, and both can use the same topic. A scanner for one
technology can't see this.

---

## Decision

- The model has a `Deployment` with containers in the sense of C4, and the relationships between them. It is part of `model.json`.
- Each technology has a small scanner that only reports `DeploymentFacts`: this file shows a service, a server, a page or a
  Dockerfile. `AbstractServiceScanner` has the shared part. Scanners for Docker Compose, Kubernetes and .NET Aspire report declared
  containers in the same form.
- `DeploymentBuilder` combines the facts of all scanners, and has no rules for a single language. It connects
  containers by names that are the same everywhere: hosts and ports in configuration, targets of HTTP clients, topics, and
  databases in deployment files.
- `Technology` is the only list of products. It recognizes PostgreSQL in a Docker image and in the drivers of all languages.
- Deployment files win over conclusions from the code.
- `diff` and the MCP server use the deployment, so a new database or a new call between services is noticed.
- The diagrams are Mermaid flowcharts in the colours of C4.

---

## Alternatives Considered

- **Each language scanner connects its own services:** Calls between technologies would be missing, and the rules would be repeated.
- **Describe the system by hand in the configuration:** The description is soon outdated, which DocArchitect is meant to prevent.
- **Mermaid's C4 diagrams:** They place boxes in a grid and draw arrows across them.

---

## Consequences

- A new technology needs one scanner, and its services are connected to all others.
- Python and Ruby projects have one component for each directory with dependencies, like the other technologies. The first
  comparison with an older saved model reports these components and their libraries as changes.
- Connections that aren't in the code or configuration, such as addresses from a service registry at run time, are missing.
- Names can differ between platforms, such as Docker Compose and Kubernetes. The builder merges two containers if they have the same
  code, or if each platform has only one database or broker of that product.
- Frameworks such as Laravel have their connections in configuration instead of libraries. Scanners report them as resources, and
  the processes that run the same code. What deployment files declare comes first.
- Helm templates aren't read, because that needs Helm and the values of an environment.
