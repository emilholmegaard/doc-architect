---
id: adr-031-measure-with-open-source-systems
title: "ADR-031: Measure the Result with Open Source Systems"
description: A benchmark with known answers, settings read as the tools read them, and a view of several repositories
tags:
  - adr
  - scanner
  - deployment
---

# ADR-031: Measure the Result with Open Source Systems

| Property | Value |
|----------|-------|
| **Status** | Accepted |
| **Date** | 2027-01-02 |
| **Deciders** | Development Team |
| **Technical Story** | It was unknown how much of a real system the result has |

---

## Context

Small test projects show that a scanner works. They don't show how much is missing in a real system, with several languages, generated settings
and services in separate repositories.

Twelve open source systems were compared with what their own code and settings say. On average, 41% was found. The largest gaps:

- Docker Compose files with values in `.env`, `env_file` or YAML anchors. In the OpenTelemetry demo, 3 of 38 connections were found.
- Host names in code, such as `http://catalogue` in JavaScript, and in mounted files such as `nginx.conf`.
- No scanner for Rust, Elixir, NestJS, Next.js, Prisma and the schema of Rails.
- A scan searched the whole project again for each file pattern. The largest systems took two to three minutes.

---

## Decision

- `benchmark/` has the systems, their known answers and a script that compares them. A change of a scanner is measured there first. Found connections
  that aren't in the known answers count as wrong, so guessing doesn't help.
- `ComposeFile` reads a Compose file as Docker Compose does, and adds the text of mounted configuration files.
- A URL with the name of a container is a call to it, in code of any language. Comments don't count.
- Three or more containers with the same image and no code in the project are one application, and the description names them.
- `AbstractSourceScanner` reads files, and connects tables when all files are read. A scanner for an ORM or a web framework only has to understand
  one file.
- If a schema has the current tables (Prisma, Diesel), SQL migrations next to it are left out. They also have tables that are gone.
- A directory with several checkouts is one system. Services are grouped by repository, and a second diagram has the connections between repositories.
- All scanners of a scan share one list of files.

---

## Consequences

### Positive

- The average is 96%. The slowest scan takes about 30 seconds on a laptop.
- The next gap to close is a number and not an opinion.

### Negative

- The known answers are for one commit of each system, and have to be checked again when a system is updated.
- Endpoints and tables are compared by number. A wrong name doesn't show.
- A name in a URL can be something else than the container with that name.
- Addresses that a service only gets while it runs are not found. In Sock Shop, the order service gets the addresses of two services in a request.

---

## Alternatives Considered

- **Only unit tests**: They have the cases that someone thought of.
- **Tracing in a running system**: It shows all connections that are used, but needs a running system with traffic.
- **One model per repository, combined later**: It works without all checkouts, but a host name can only be matched with all services at hand. It
  can be added when the repositories can't be checked out together.

---

## References

- [ADR-029: Deployment model](029-deployment-model.md)
- [ADR-030: Routes and blind spots](030-routes-and-blind-spots.md)
- [Scanner reference](../scanners.md)
