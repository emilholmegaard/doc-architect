---
id: adr-034-code-structure
title: "ADR-034: Classes for C4 Level 4"
description: An optional file with classes, their fields and methods, and how they use each other
tags:
  - adr
  - c4
  - model
---

# ADR-034: Classes for C4 Level 4

| Property | Value |
|----------|-------|
| **Status** | Accepted |
| **Date** | 2027-01-02 |
| **Deciders** | Development Team |
| **Technical Story** | The result had C4 levels 1 to 3, but not the code level |

---

## Context

The fourth level of the C4 model shows the classes in a component. It is useful for the part of a system that someone is about to change, and too much for all
of it. A system can have thousands of classes.

---

## Decision

- `scan --code` writes `code.json` next to `model.json`. It has classes, interfaces, records and enums, with fields, methods, parents, the classes
  they use, the container, the file and the line.
- It is a separate file. `model.json` stays small enough to compare in a pull request.
- No diagram is generated for all classes. The file is for tools that draw the chosen component.
- One reader with rules for each language finds the definitions. It doesn't build a syntax tree.
- A use is only kept when it points at a class in the project.

---

## Consequences

### Positive

- A viewer can go from the system to a class without the source code.
- The same file works for all languages.

### Negative

- A language with unusual syntax can lose methods or types.
- Two classes with the same name can be confused when nothing else tells them apart.

---

## Alternatives Considered

- **A syntax tree for each language**: More exact, but it needs a grammar for each one, and the diagram only needs names and types.
- **Classes in `model.json`**: The file would be several times larger for everyone.

---

## References

- [ADR-033: Evidence for connections](033-evidence-for-connections.md)
- [C4 model](https://c4model.com)
