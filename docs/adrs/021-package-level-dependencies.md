---
id: adr-021-package-level-dependencies
title: "ADR-021: Package-Level Internal Dependencies"
description: Report dependencies between packages, not classes, and judge new ones by whether the packages already existed
tags:
  - adr
  - architecture
  - scanners
---

# ADR-021: Package-Level Internal Dependencies

| Property | Value |
|----------|-------|
| **Status** | Accepted |
| **Date** | 2026-12-30 |
| **Deciders** | Development Team |
| **Technical Story** | [Issue #49](https://github.com/emilholmegaard/doc-architect/issues/49) |

---

## Context

Build files show dependencies between projects. Inside one project, such as a FastAPI or Spring Boot service, nothing
showed that the web layer had started to use the database directly. The issue proposed relationships between classes,
with types such as `COMPOSITION` and `USAGE`.

---

## Decision

- Five scanners read Java, Python, C#, Go and JavaScript/TypeScript. They share `AbstractPackageDependencyScanner`.
- A dependency goes from one package to another. It has the relationship type `IMPORTS`.
- Packages are IDs in relationships, such as `backend:app/core`, and not components.
- Imports that match no package in the project are libraries, so there is no list of standard libraries to maintain.
- `diff` rates a new dependency between two known packages as significant. If one of the packages is new, it is minor.
  A new circular dependency is always significant.

---

## Rationale

- **Packages instead of classes:** every feature adds dependencies between classes. A check that reports all of them
  is soon ignored, and a diagram of them can't be read.
- **Not components:** packages would fill the C4 diagrams and the component catalog.
- **Imports instead of full syntax trees:** in Python, Go, C# and JavaScript, imports have a simple form, so patterns
  are enough and much faster than ANTLR. The ANTLR grammars also can't read TypeScript. This is an exception to
  ADR-011. Java uses JavaParser, because classes can be used without an import.

---

## Consequences

- A package that neither imports nor is imported isn't in the model. Its first dependency is therefore minor.
- C# `global using` directives are left out, because they apply to a whole project.
- Dependencies that only exist at runtime, for example through reflection or a dependency injection container, aren't found.
- Ruby has no scanner, because Rails loads classes without imports.
- PHP has had one since January 2027. Its older scanner still reports classes for the C4 component diagram.
- Large applications can have one circle with most of their packages. Pairs that use each other directly are therefore listed on
  their own, and `diff` also reports a new pair inside a known circle.
