---
id: adr-027-dependency-updates
title: "ADR-027: Dependency Updates and Test Fixtures"
description: Group dependency updates, and only update test fixtures when they have a known vulnerability
tags:
  - adr
  - architecture
  - security
  - dependencies
---

# ADR-027: Dependency Updates and Test Fixtures

| Property | Value |
|----------|-------|
| **Status** | Accepted |
| **Date** | 2026-12-30 |
| **Deciders** | Development Team |
| **Technical Story** | [Pull request #288](https://github.com/emilholmegaard/doc-architect/pull/288) |

---

## Context

Dependabot opened one pull request for each dependency, and they conflicted with each other. The repository also has small
example projects as test fixtures. They are never installed, but their dependencies cause security alerts.

GitHub's dependency graph for a Python fixture can also be outdated. Nine alerts stayed open after the fixture had been updated,
because the graph wasn't refreshed. A later change to a fixture's own dependency file did start a refresh, but a change to
`dependabot.yml` didn't.

---

## Decision

- Minor and patch updates are grouped, with one pull request for each ecosystem. Major updates get their own.
- Java stays on the LTS version from [ADR-020](020-upgrade-java-21-to-25.md), so major updates of the Java image are ignored.
- The Python fixtures aren't listed in `dependabot.yml`, so they get no version updates. Dependabot still tries to make
  security updates for them.
- Alerts in fixtures are fixed by updating the fixture, and aren't dismissed.

---

## Alternatives Considered

- **Dismiss alerts in fixtures:** New alerts for the same package would come back, and dismissed alerts are easy to forget.
- **Remove the versions from the fixtures:** Scanners have to read versions, so the fixtures need them.
- **Ordinary updates for fixtures:** They would give pull requests without any benefit.

---

## Consequences

- An open alert is a reason to act, wherever it is.
- If an alert stays open after an update, compare the versions in the dependency graph with the file, and change the file again.
