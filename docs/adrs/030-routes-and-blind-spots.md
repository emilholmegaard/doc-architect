---
id: adr-030-routes-and-blind-spots
title: "ADR-030: Read Routes with Shared Code and Report What Isn't Read"
description: One way to follow route groups in all languages, and a message for each framework without a scanner
tags:
  - adr
  - scanner
  - api
---

# ADR-030: Read Routes with Shared Code and Report What Isn't Read

| Property | Value |
|----------|-------|
| **Status** | Accepted |
| **Date** | 2027-01-02 |
| **Deciders** | Development Team |
| **Technical Story** | Endpoints were missing in large open source projects |

---

## Context

A comparison with the routes in the source code of public projects showed large gaps. Mattermost has more than 600 endpoints, and none were found.
In Gitea less than half were found, and many had only the last part of their path. Micronaut had no scanner. In .NET minimal APIs, a route was only
found if the variable had one of four names.

There were two causes:

- Each scanner had its own regular expressions. They expected a route on one line, with a function name as the second argument.
- The result didn't say that something was missing. "0 endpoints" looked like a service without an API.

---

## Decision

- `SourceText` finds the arguments, the block and the receiver of a call, without comments. It works for languages with C-like syntax.
- `RouteGroups` knows the path before a route, by variable and position. Groups can be in groups, and a path can come from a caller or from a
  mounted router. The scanners for Go and .NET use it.
- `JvmAnnotations` reads annotations in Java and Kotlin. `AbstractJvmApiScanner` turns them into endpoints, so a scanner for a framework only
  says what its annotations mean. Java scanners that use JavaParser stay as they are.
- `BlindSpots` has a list of languages and frameworks without a scanner. If a project uses one of them, the quality report has a warning. It also
  warns if code looks like an API and no endpoints were found. When a scanner is added, its entry moves out of the list.

---

## Consequences

- Endpoints have their full path, so saved models of Go and .NET projects change once. `diff` reports this after the upgrade if the baseline is older.
- A route whose path is calculated at run time isn't found.
- If a function adds routes for two callers, only the path of the first one is used.
- The warnings are as good as the list. A framework that isn't in it is still missed without a message.

---

## Alternatives Considered

- **Tree-sitter or a compiler for each language**: more exact, but adds native libraries or tools that the scanned project must be able to build with.
- **Semgrep**: finds patterns in many languages, but doesn't combine the parts of a path across files.
- **Only warn by file type**: easy, but a warning about every unread file is noise.

---

## References

- [ADR-011](011-ast-first-parsing-strategy.md)
- [ADR-018](018-scanner-enhancement-strategy.md)
- [Scanner reference](../scanners.md)
