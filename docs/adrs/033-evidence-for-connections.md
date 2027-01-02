---
id: adr-033-evidence-for-connections
title: "ADR-033: Evidence for Connections, External Systems and Libraries"
description: Each connection, external system and library says which file it comes from
tags:
  - adr
  - deployment
  - dependencies
---

# ADR-033: Evidence for Connections, External Systems and Libraries

| Property | Value |
|----------|-------|
| **Status** | Accepted |
| **Date** | 2027-01-02 |
| **Deciders** | Development Team |
| **Technical Story** | An architect could see that a service uses a product, but not where |

---

## Context

The container diagram had an arrow to a database or to another company's system without saying why. To check it, somebody had to search the code.
Calls in the other direction were missing: a payment provider that calls a webhook was shown as if only the system called it. For libraries, the result had
names and versions, but not whether the code uses them.

---

## Decision

- `Deployment.traces` has the reason for each connection: a library, a setting, an address in code, a webhook in or out, or a sign-in. It has the file and
  the line when they are known.
- An external system is recognised by its address, its library or the path of a webhook. Known addresses get a name, and others are shown by their domain.
- A webhook from outside is an arrow to the system. A sender that isn't known becomes "Systems that send webhooks", and is not guessed.
- `libraryUses` has for each library the file that declares it, and the files that import it. Zero files means that no import was found. It doesn't mean that
  the library is unused, because frameworks load libraries by name.
- Addresses in tests, examples, documentation and comments don't count, and neither does the system's own domain.

---

## Consequences

### Positive

- Each statement in the diagrams can be checked in the code.
- The context diagram (C4 level 1) shows who calls the system, and not only who it calls.
- A tool that knows vulnerable libraries can show where they are used.

### Negative

- `model.json` is larger.
- The name of a package and of its import can differ. Common pairs are known, and others show as zero files.
- Addresses that are only set in production are not found.

---

## Alternatives Considered

- **Evidence as text in the description**: Another tool can't read it.
- **All addresses, without filters**: The first try showed test data and the system's own domain as external systems.

---

## References

- [ADR-029: Deployment model](029-deployment-model.md)
- [ADR-031: Measure the result](031-measure-with-open-source-systems.md)
