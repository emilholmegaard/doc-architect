---
name: architecture
description: Look up the architecture of the current project with DocArchitect, or check how the current changes affect it. Use for questions about components, dependencies, API endpoints, database models or message flows across a project, before a change that affects several components, and before a pull request with new dependencies, or with database or API changes.
---

# Architecture

The `doc-architect` MCP server scans the source code of the project and answers questions about it. It only reads.

## Before a larger change

1. Use `architecture_overview` to see the components and how they depend on each other.
2. Use `find_dependencies` for each component, package or library you will change, rename or remove. "Used by" shows what can break.
3. Use `list_endpoints`, `list_entities` or `list_message_flows` with a `filter` if the change touches an API, a database or messages. Before you rename a topic or change a message, check who else sends or receives it.

Follow the structure that is there. If the task needs a new dependency between components, a new external library, or a change that breaks an API or a database model, say so before you make it.

## After the change

1. Use `check_changes`. It compares the working copy with the commit where the branch left the main branch.
2. Tell the user about breaking and significant changes in plain words, and which of them the task needed.
3. If a change wasn't intended, such as a new circular dependency, suggest a fix.

## Limits

- The scan can miss things, such as endpoints that are created at runtime. An empty answer isn't proof. Check the code when it matters.
- Test code is left out unless `docarchitect.yaml` includes it.
- If the server isn't available, check that Docker is running, and that the image is downloaded.
