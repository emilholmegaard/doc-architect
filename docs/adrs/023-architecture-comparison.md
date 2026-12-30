---
id: adr-023-architecture-comparison
title: "ADR-023: Architecture Comparison in Pull Requests"
description: Compare the architecture of a pull request with its target branch and rate each change by severity
tags:
  - adr
  - architecture
  - diff
  - ci-cd
---

# ADR-023: Architecture Comparison in Pull Requests

| Property | Value |
|----------|-------|
| **Status** | Accepted |
| **Date** | 2026-12-30 |
| **Deciders** | Development Team |
| **Technical Story** | [Pull request #289](https://github.com/emilholmegaard/doc-architect/pull/289) |

---

## Context

A large architecture change, for example made by an AI agent, can hide in a pull request where every file looks reasonable.
DocArchitect should notice it. The first version of `diff` compared lists of components and endpoints, but ignored internal
dependencies, foreign keys and nullability.

---

## Decision

- `diff` compares two architecture models. It doesn't compare source code or generated documents.
- Each change is breaking, significant or minor. `--fail-on` sets the lowest severity that stops a build.
  [Architecture Guard](../architecture-guard.md) lists the severities.
- The exit code is 1 for changes at that severity and 2 if the comparison isn't reliable. A scanner that fails is such a case,
  because its missing findings would look like removed architecture.
- The example workflow scans both the target branch and the pull request with the same version. No baseline is stored.
- A person approves an intended change with the label `architecture-approved`.

---

## Alternatives Considered

- **A baseline in the repository:** It becomes outdated, and the pull request that changes the architecture could also change
  the baseline. `--baseline` still supports a saved file for use outside pull requests.
- **Fail on every change:** New endpoints and minor updates are normal work, and a check that always fails is ignored.
- **Rules for allowed dependencies:** They need setup in each project, such as ArchUnit has. The comparison works without any.

---

## Consequences

- The scan runs twice in each pull request.
- Scanners must give the same result for the same code, whatever directory it is in.
- Only new changes are reported. Problems that exist already, such as an old circular dependency, aren't.
- Anyone who can add labels can approve a change.
