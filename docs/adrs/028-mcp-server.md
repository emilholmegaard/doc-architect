---
id: adr-028-mcp-server
title: "ADR-028: Local MCP Server for AI Assistants"
description: Let AI assistants ask about the architecture through a local MCP server that runs in Docker
tags:
  - adr
  - architecture
  - mcp
  - ai
  - cli
---

# ADR-028: Local MCP Server for AI Assistants

| Property | Value |
|----------|-------|
| **Status** | Accepted |
| **Date** | 2026-12-30 |
| **Deciders** | Development Team |
| **Technical Story** | [Pull request #295](https://github.com/emilholmegaard/doc-architect/pull/295) |

---

## Context

AI assistants change more and more code, but see only the files they open. They can add a dependency in the wrong direction
without noticing. DocArchitect knows the architecture, but its output is documents for people. The saved model of a large
project is almost 2 MB, which is too much for a conversation.

DocArchitect isn't a hosted service, and there is no plan to make it one.

---

## Decision

- `doc-architect mcp` starts an [MCP](https://modelcontextprotocol.io) server that uses standard input and output. It runs in
  the same Docker image as the other commands, on one project.
- All tools only read. The project is mounted read-only and the container needs no network.
- The answers are short Markdown texts with limits and filters, not the model.
- The project is scanned when it is needed. The model stays in memory until a file changes.
- `check_changes`, and `diff --base`, compare with the commit where the branch left the main branch. The files of that commit
  are read with JGit, so there is no saved baseline, as in [ADR-023](023-architecture-comparison.md).
- The server also answers for other tools, so an assistant needs one server and not one for each tool. It reads their findings
  from a directory in a common format. It doesn't start the tools, because that would need Docker inside the container.
- The protocol comes from the official Java SDK, without a web framework.
- A Claude Code plugin in `claude-plugin/` starts the server, and adds a skill and an optional check when Claude finishes.
  The repository is its own plugin marketplace.

---

## Alternatives Considered

- **A hosted server:** It would need access to source code, and has to be operated.
- **Only instructions to run the command-line tool:** This works for assistants with a terminal, but each question needs a
  new scan, and the assistant has to read large documents.
- **The `git` program instead of JGit:** It would have to be added to the image, and refuses to read a repository that
  belongs to another user unless it is configured.
- **Always check when Claude finishes:** A scan of a large project takes a minute, so it is a choice.

---

## Consequences

- The image contains the MCP SDK and JGit, which must be kept up to date.
- The names and arguments of the tools are an interface. The skill refers to them.
- The check in the plugin helps to notice changes, but doesn't enforce anything. That is still the job of the pull request.
- Standard output is reserved for the protocol, so nothing in the core may print to it during a scan.
