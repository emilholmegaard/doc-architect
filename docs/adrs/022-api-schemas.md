---
id: adr-022-api-schemas
title: "ADR-022: Fields of API Types"
description: Read the fields of request and response types, starting from the endpoints
tags:
  - adr
  - architecture
  - scanners
---

# ADR-022: Fields of API Types

| Property | Value |
|----------|-------|
| **Status** | Accepted |
| **Date** | 2026-12-30 |
| **Deciders** | Development Team |
| **Technical Story** | [Issue #76](https://github.com/emilholmegaard/doc-architect/issues/76) |

---

## Context

API scanners recorded the names of request and response types, but not their fields. The OpenAPI export had no schemas,
and `diff` couldn't notice that a response had lost a field.

---

## Decision

- Three scanners read Java, C# and Python. They share `AbstractApiSchemaScanner` and run after the API scanners.
- They start with the type names in the endpoints and follow the types of the fields. Only files that declare one of those
  types are parsed, so internal classes stay out of the model.
- API types have their own list, `apiSchemas`, in the model. They aren't data entities, because those are what is stored.
- Services can have types with the same name. The one closest to the endpoint in the directory tree is used. If two are
  equally close, the export only has the name.
- `diff` rates a removed field, a changed type, a removed enum value and a field that became required as breaking.

---

## Consequences

- The OpenAPI export has full schemas for the three languages.
- Existing baselines have no `apiSchemas`, so the first `diff` after an upgrade reports all API types as new, as minor changes.
- Names changed by a serializer's settings, such as Jackson's `PropertyNamingStrategies`, aren't known. Annotations on the
  field are.
