---
id: ai-assistants
title: AI Assistants
description: Use DocArchitect as a tool in Claude Code and other AI assistants
tags:
  - ai
  - mcp
  - architecture
---

# AI Assistants

An AI assistant normally learns about a project by reading files one at a time. With DocArchitect it can ask what the
components are, what depends on them, and how its own changes affect the architecture.

DocArchitect runs on your computer in Docker. The project is mounted read-only and the container has no network, so
DocArchitect itself sends nothing anywhere. The assistant gets the answers, like it does when it reads a file.

Download the image first, because the download can take longer than an assistant waits for a server to start:

```bash
docker pull ghcr.io/emilholmegaard/doc-architect:latest
```

Run the same command to update DocArchitect.

## Claude Code

Install the plugin:

```bash
claude plugin marketplace add emilholmegaard/doc-architect
```

```bash
claude plugin install doc-architect@doc-architect
```

It has three parts:

- **Tools** to ask about the architecture
- **A skill** that tells Claude to look at the architecture before larger changes, and to check it afterwards
- **A check when Claude finishes**, which is off until you turn it on

The check compares your working copy with the commit where the branch left the main branch. If it finds breaking or
significant changes, Claude tells you about them before it stops. It runs only if files have changed, and gives each report
once. The first check on a branch scans the project twice, and later ones scan it once.

Change the settings with `/plugin`:

| Setting | Default | Meaning |
|---------|---------|---------|
| `check_on_stop` | `false` | Check the architecture when Claude finishes |
| `severity` | `significant` | Least severe change to report: `breaking`, `significant` or `minor` |
| `image` | `ghcr.io/emilholmegaard/doc-architect:latest` | Docker image, for example a fixed version |

The plugin needs Docker, Git and `sh`. On Windows, use it in WSL.

## Other assistants

Any assistant that can start a local MCP server can use the tools. Use the full path of the project:

```json
{
  "mcpServers": {
    "doc-architect": {
      "command": "docker",
      "args": [
        "run", "--rm", "-i", "--network", "none",
        "--mount", "type=bind,src=/path/to/project,dst=/workspace,readonly",
        "ghcr.io/emilholmegaard/doc-architect:latest", "mcp"
      ]
    }
  }
}
```

In Claude Desktop, this goes in `claude_desktop_config.json`. The server knows one project. To ask about
several systems, see [One server for all your systems](#one-server-for-all-your-systems).
Chats on a website can't start programs on your computer, and can't use it.

## Tools

| Tool | Answer |
|------|--------|
| `architecture_overview` | Components, how they depend on each other, and the most used libraries |
| `find_dependencies` | What a component or package uses and what uses it, or which components use a library |
| `list_endpoints` | API endpoints with request and response types |
| `list_entities` | Database tables and collections with keys and fields |
| `list_message_flows` | Events with the services and files that send and receive them |
| `check_changes` | [Architecture changes](architecture-guard.md#what-it-notices) since the branch left the main branch, including uncommitted ones |

The lists can be filtered. They show 50 elements unless the assistant asks for more, so a large project doesn't fill the
conversation. The project is scanned at the first question, and again when files have changed.

The server uses `docarchitect.yaml` if the project has one.

## One server for all your systems

With `--systems`, one server answers about every system you have scanned. It reads the saved results, so it doesn't need
the source code. The directory has one directory for each system, with the `model.json` of its scan, and with the
[findings of other tools](#findings-of-other-tools) in a directory `findings` or `ai-insights` if you have them:

```
output/
├── shop/doc-architect/model.json
├── shop/findings/trivy.json
└── billing/model.json
```

```bash
docker run --rm -i --network none --mount type=bind,src=/path/to/output,dst=/systems,readonly \
  ghcr.io/emilholmegaard/doc-architect:latest mcp --systems /systems
```

| Tool | Answer |
|------|--------|
| `list_systems` | All systems with their size and technologies |
| `search_systems` | Which systems use a library, product, external service, table or endpoint, with versions and files |

The other tools need the name of a system. `check_changes` isn't there, because it needs the code.

## Keep everything on your own hardware

The server never uses the network, and with `--network none` Docker enforces it. What the server answers goes to the model
of your assistant, so **the model decides whether anything leaves your computer**. Use a model that runs on your own
hardware, for example with [Ollama](https://ollama.com).

Ollama runs the model, but it doesn't connect to MCP servers itself. Use it with an assistant that can, such as
[OpenCode](https://opencode.ai). In `opencode.json` of OpenCode 2, allow only the local provider:

```json
{
  "$schema": "https://opencode.ai/config.json",
  "enabled_providers": ["ollama"],
  "model": "ollama/qwen3:8b",
  "share": "disabled",
  "provider": {
    "ollama": {
      "npm": "@ai-sdk/openai-compatible",
      "options": {"baseURL": "http://localhost:11434/v1"},
      "models": {"qwen3:8b": {"tools": true}}
    }
  },
  "mcp": {
    "servers": {
      "architecture": {
        "type": "local",
        "command": ["docker", "run", "--rm", "-i", "--network", "none",
          "--mount", "type=bind,src=/path/to/output,dst=/systems,readonly",
          "ghcr.io/emilholmegaard/doc-architect:latest", "mcp", "--systems", "/systems"]
      }
    }
  }
}
```

- `opencode mcp list` shows if the server is connected, and `opencode models` which models can be used. Without `enabled_providers`, the list has
  models in the cloud too.
- Ollama also offers models that run in its cloud, with `cloud` in their names. Start it with `OLLAMA_NO_CLOUD=1` to turn them off.
- The model needs to support tools. Give it a context of at least 16,000 tokens with `OLLAMA_CONTEXT_LENGTH`.
- The assistant itself can use the internet, for example for updates. Block that in your firewall if the results are confidential.

## Findings of other tools

The server can also answer for other tools, such as security scanners. The assistant then needs only one server. Save
their findings in one directory, with one JSON file for each tool, and add the directory to `docarchitect.yaml`:

```yaml
findings:
  directory: analysis/findings
```

Or use the option `--findings`, for example if the findings aren't in the project. The server then has two more tools:

| Tool | Answer |
|------|--------|
| `findings_overview` | What each tool found, with the number of findings for each severity |
| `search_findings` | Findings of all tools, the most severe first, with the files that show them |

The files have the format of [sokrates-skills](https://github.com/zeljkoobrenovic/sokrates-skills), so
[Sokrates](https://sokrates.dev) can show the same files in its report. DocArchitect only reads them, and doesn't run the tools.

## Limits

- The scan can miss things, so an assistant shouldn't treat an empty answer as proof. See the
  [limits of the comparison](architecture-guard.md#limits).
- The check helps you notice changes, but an assistant could ignore it. Use the
  [check in pull requests](architecture-guard.md#in-pull-requests) to stop changes that nobody has approved.
- In a Git worktree, the main repository must also be mounted, at the same path as on your computer. The plugin does this.
- Git submodules aren't part of the commit that is compared with, so their contents are reported as added.
