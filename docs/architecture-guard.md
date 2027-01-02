---
id: architecture-guard
title: Architecture Guard
description: Notice changes to dependencies, database models and APIs before they are merged
tags:
  - ci
  - diff
  - architecture
---

# Architecture Guard

A pull request can change the architecture without anybody noticing, especially if it is large or written by an AI.
`doc-architect diff` compares two versions of a project and lists what changed in its structure.

## What it notices

| Severity | Changes |
|----------|---------|
| Breaking | Removed projects, endpoints, tables, columns and message flows. Changed column types, primary keys, request, response and message types. Columns that become required. Fields that API types lose, or that change type or become required, and removed enum values |
| Significant | New dependencies between existing packages. New or removed internal dependencies, service calls, external dependencies and foreign keys. New circular dependencies, also between two packages that were already part of a larger circle. Major version updates. New projects, tables, message flows and required columns. New services, databases, caches and brokers, and new connections between them, in any technology. Columns that become optional |
| Minor | Dependencies of new packages, removed package dependencies, new endpoints, new API types, new optional columns and fields, new enum values, minor version updates, test dependencies, and classes such as Spring services |

`--fail-on significant` makes the command fail if there are changes of that severity or higher.

| Exit code | Meaning |
|-----------|---------|
| 0 | No changes at the chosen severity |
| 1 | Changes that need approval |
| 2 | The comparison isn't reliable, for example because a build file can't be read |

## In pull requests

Copy [architecture-check.yml](https://github.com/emilholmegaard/doc-architect/blob/main/examples/architecture-check.yml)
to `.github/workflows/`, and make the check required in the branch protection rules.

The workflow scans the target branch and the pull request, and shows the report in the run's summary.
There is no saved baseline that can become outdated or be changed in the same pull request.

If a change is intended, add the label `architecture-approved`. Anyone who can add labels can approve,
so an AI agent shouldn't have that permission. Also protect `.github/workflows/` and `docarchitect.yaml` with
[CODEOWNERS](https://docs.github.com/en/repositories/managing-your-repositorys-settings-and-features/customizing-your-repository/about-code-owners),
because a pull request can change the check itself.

## Before a commit

Compare the working copy, including changes that aren't committed, with the commit where the branch left the main branch:

```bash
docker run --rm -v "$(pwd):/workspace:ro" \
  ghcr.io/emilholmegaard/doc-architect:latest diff --base auto
```

`--base` also takes the name of a branch, tag or commit. An AI assistant can do the same check. See
[AI Assistants](ai-assistants.md).

You can also compare with a saved model:

```bash
docker run --rm -v "$(pwd):/workspace:ro" \
  ghcr.io/emilholmegaard/doc-architect:latest diff --baseline docs/architecture/model.json
```

Create both models with the same version of DocArchitect and in the same way. A newer version can find more, which
looks like a change. In Docker, the project itself is named after the mounted directory.

## Limits

- Fields of API types are read for Java, C# and Python. See [ADR-022](adrs/022-api-schemas.md).
- If the baseline has no package dependencies for a language, circular dependencies in that language aren't reported as new. Save a new
  baseline after an update that adds a language.
- Dependencies between packages come from imports in Java, Python, C#, Go, JavaScript/TypeScript and PHP. What a dependency
  injection container or reflection connects at runtime isn't found. See [ADR-021](adrs/021-package-level-dependencies.md).
- Build files are read as text and not executed, so dependencies that a build script calculates are missing.
- Service calls are found in Java code, from Feign and Micronaut clients, `RestTemplate` and `WebClient`. For all technologies, they
  are found in Docker Compose files, Kubernetes manifests, .NET Aspire hosts and configuration files. See [ADR-029](adrs/029-deployment-model.md).
- The configuration is part of the scan. If somebody excludes a scanner, its findings are reported as removed.
