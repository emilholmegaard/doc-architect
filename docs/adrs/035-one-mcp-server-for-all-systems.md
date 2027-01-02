---
id: adr-035-one-mcp-server-for-all-systems
title: "ADR-035: One MCP Server for All Systems, on Your Own Hardware"
description: The MCP server can answer from saved results of several systems, without code and without network
tags:
  - adr
  - mcp
  - security
---

# ADR-035: One MCP Server for All Systems, on Your Own Hardware

| Property | Value |
|----------|-------|
| **Status** | Accepted |
| **Date** | 2027-01-02 |
| **Deciders** | Development Team |
| **Technical Story** | An architect wants to ask questions about all systems with a local model |

---

## Context

The MCP server answered about one project, and needed its code. An architect is responsible for many systems, and may not be allowed to send anything about
them to a cloud service. Other tools, such as Sokrates, Trivy and Gitleaks, know things about the same systems.

---

## Decision

- DocArchitect has the only MCP server. It reads the saved findings of other tools, and doesn't start them or connect to their servers.
- `mcp --systems <directory>` answers from the saved results of all systems in a directory. `list_systems` and `search_systems` work across them, and the
  other tools take the name of a system.
- The server doesn't use the network, and only reads. It works with `--network none` and a read-only mount.
- The name of a system must be in the list, so it can't lead to another directory.
- The server doesn't choose a model. The model decides whether answers leave the computer, and the documentation shows a setup with a local one.

---

## Consequences

### Positive

- One server to set up, for all systems and tools.
- Questions such as "which systems use this library?" have an answer.
- With a local model, nothing leaves the computer.

### Negative

- The answers are as old as the last scan.
- `check_changes` needs the code, and isn't there with `--systems`.
- Small local models choose tools less well than large ones.

---

## Alternatives Considered

- **One MCP server for each tool**: More to set up, and the model has to combine them.
- **A hosted server**: DocArchitect is a tool that runs where the code is.

---

## References

- [AI assistants](../ai-assistants.md)
- [Model Context Protocol](https://modelcontextprotocol.io)
