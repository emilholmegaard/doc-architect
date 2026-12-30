---
id: adr-024-saved-model-and-output-layout
title: "ADR-024: Saved Model and Output Layout"
description: Save the architecture model as JSON for other commands, and place documents by topic
tags:
  - adr
  - architecture
  - output
  - export
---

# ADR-024: Saved Model and Output Layout

| Property | Value |
|----------|-------|
| **Status** | Accepted |
| **Date** | 2026-12-30 |
| **Deciders** | Development Team |
| **Technical Story** | [Issue #76](https://github.com/emilholmegaard/doc-architect/issues/76), [Issue #146](https://github.com/emilholmegaard/doc-architect/issues/146) |

---

## Context

`generate` and `diff` need the result of a scan, and other tools should be able to use it. The generated documents were
all in one directory, and two generators could write the same file.

---

## Decision

- `scan` writes the architecture model to `model.json` by default. `generate` and `diff` read it.
- Lists are sorted and paths are relative to the project, so unchanged code gives an identical file.
- `OutputLayout` decides the path of each document from the generator and the diagram type. Documents are placed by topic,
  such as `api/` and `data/`. The setting `output.layout: flat` puts them all in one directory.
- Generators return content and don't know where it is saved. The renderer from
  [ADR-013](013-renderer-output-destinations.md) writes the files.
- REST endpoints can also be exported as OpenAPI 3.0. This is off by default.

---

## Alternatives Considered

- **Scan again in each command:** It is slow for large projects, and `diff` couldn't compare with an older version.
- **Only an OpenAPI export:** It has no place for dependencies, database models or message flows.
- **Paths chosen by the generators:** This is what let two of them overwrite each other's files.

---

## Consequences

- The names of the fields in the model are an interface. Fields can be added, but renaming one breaks saved models.
- Models from different versions of DocArchitect can differ even if the code is the same. Compare models from the same version.
- [Model and OpenAPI Export](../model-export.md) must be updated when the model changes.
