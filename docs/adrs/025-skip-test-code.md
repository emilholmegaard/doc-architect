---
id: adr-025-skip-test-code
title: "ADR-025: Skip Test Code by Default"
description: Leave test code out of the architecture unless the configuration includes it
tags:
  - adr
  - architecture
  - scanners
  - configuration
---

# ADR-025: Skip Test Code by Default

| Property | Value |
|----------|-------|
| **Status** | Accepted |
| **Date** | 2026-12-30 |
| **Deciders** | Development Team |
| **Technical Story** | [Issue #107](https://github.com/emilholmegaard/doc-architect/issues/107) |

---

## Context

Scanners read all files, so controllers, entities and dependencies that only exist in tests were shown as part of the
architecture. A test fixture could look like a service.

---

## Decision

- Files that match a list of common test paths and names, such as `**/test/**` and `**/*_test.go`, are skipped.
- `scanners.includeTestCode: true` includes them, and `scanners.testCodePatterns` replaces the list.
- `ScanContext.findFiles` applies the filter, so it is the same for all scanners, including those in plugins.
- Patterns are matched against the path inside the scanned directory. A project in a directory called `test` can be scanned.

---

## Alternatives Considered

- **A filter in each scanner:** New scanners would have to remember it.
- **Include test code and mark it:** Every generator and comparison would have to handle the mark. It can be added if test
  coverage of components is wanted, which is phase 2 of the issue.

---

## Consequences

- Projects that only contain tests, such as eShopOnWeb's test projects, no longer appear in the documentation.
- Production code in a directory such as `tests/` is missed until the patterns are changed.
