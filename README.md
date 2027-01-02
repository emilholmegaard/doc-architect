# Documentation Architecture

# DocArchitect

**Automated Architecture Documentation Generator from Source Code**

DocArchitect scans your codebase and automatically generates architecture documentation including dependency graphs, API documentation, ER diagrams, message flow diagrams, and C4 models.

## Features

- 🔍 **Multi-language support**: Java, Python, C#/.NET, JavaScript/TypeScript, Go, PHP, Ruby
- 📊 **Output formats**: Mermaid diagrams in Markdown, Markdown catalogs, JSON model, OpenAPI, Sokrates scope
- 🗄️ **Data models**: JPA, MongoDB, SQLAlchemy, Django ORM, Entity Framework, Eloquent, Doctrine, SQL migrations
- 📡 **API detection**: REST, GraphQL, gRPC
- 📬 **Messaging support**: Kafka, Kafka Streams, RabbitMQ, Celery, Faust, Sidekiq, MassTransit, NServiceBus, Avro schemas
- 🔀 **Events between services**: Matches senders and receivers across services and repositories, and exports AsyncAPI
- 🔁 **Change detection**: Notice new dependencies, circular dependencies, database changes and breaking API changes in pull requests
- 🤖 **AI assistants**: Claude Code and other assistants can ask about the architecture and check their own changes
- 🐳 **Docker packaged**: Run anywhere without dependencies
- 🔌 **Plugin architecture**: Easy to extend with custom scanners

## Quick Start

```bash
# Run the published image under a short name
alias doc-architect='docker run --rm --user "$(id -u):$(id -g)" -v "$(pwd):/workspace" ghcr.io/emilholmegaard/doc-architect:latest'

# Create docarchitect.yaml in your project (optional)
doc-architect init

# Write documentation to docs/architecture
doc-architect scan
```

`--user` makes the generated files belong to you. The container's own user can't write to your project on Linux.

## Commands

| Command | Purpose |
|---------|---------|
| `init` | Create a `docarchitect.yaml` with default settings |
| `validate` | Check `docarchitect.yaml` for unknown settings, scanners and missing directories |
| `scan` | Scan the project and write the documentation. `--dry-run` only prints a summary, and `--code` also writes the classes to `code.json` |
| `generate --type er-diagram` | Create diagrams again from the saved `model.json`, without scanning |
| `diff --baseline model.json` | List what changed since a saved model |
| `diff --base main` | List what changed since the branch left another branch |
| `mcp` | Answer questions from AI assistants. See [AI Assistants](docs/ai-assistants.md) |
| `list scanners` | List scanners, generators or renderers |

`doc-architect <command> --help` lists all options.

## Architecture

```
┌─────────────────────────────────────────────────────────────────────┐
│                      DocArchitect CLI (Picocli)                     │
├─────────────────────────────────────────────────────────────────────┤
│                                                                     │
│  ┌──────────────┐    ┌───────────────────┐    ┌──────────────────┐  │
│  │   Scanners   │─ ─▶│ ArchitectureModel │───▶│    Generators   │  │
│  │  (Scanner)   │    │  (Intermediate)   │    │(DiagramGenerator)│  │
│  └──────────────┘    └───────────────────┘    └──────────────────┘  │
│         │                                              │            │
│         ▼                                              ▼            │
│  ┌──────────────┐                            ┌──────────────────┐   │
│  │ ServiceLoader│                            │  OutputRenderer  │   │
│  │   (SPI)      │                            │                  │   │
│  └──────────────┘                            └──────────────────┘   │
│                                                                     │
├─────────────────────────────────────────────────────────────────────┤
│                          Scanner Categories                         │
├─────────────────────────────────────────────────────────────────────┤
│  Dependencies:        │  APIs:              │  Messaging:           │
│  • Maven, Gradle      │  • Spring, JAX-RS   │  • Kafka              │
│  • npm                │  • FastAPI, Flask   │  • Kafka Streams      │
│  • pip/Poetry         │  • ASP.NET Core     │  • RabbitMQ           │
│  • NuGet, .sln        │  • Express.js       │  • Celery, Faust      │
│  • Go modules         │  • Laravel, Symfony │  • Sidekiq            │
│  • Composer           │  • Rails, Go routers│  • Avro schemas       │
│  • Bundler            │  • GraphQL, gRPC    │  • REST events        │
├───────────────────────┼─────────────────────┼───────────────────────┤
│  Data:                │  Structure:         │  Exports:             │
│  • JPA, MongoDB       │  • Spring components│  • JSON model         │
│  • SQLAlchemy, Django │  • Django apps      │  • OpenAPI            │
│  • Entity Framework   │  • .NET projects    │  • Sokrates scope     │
│  • Eloquent, Doctrine │  • PHP classes      │                       │
│  • SQL migrations     │  • HTTP clients     │                       │
└───────────────────────┴─────────────────────┴───────────────────────┘
```

## Scanner Configuration Modes

DocArchitect offers three flexible ways to configure which scanners analyze your codebase:

### 1. AUTO Mode (Recommended for New Projects)

Let DocArchitect automatically detect and enable all applicable scanners based on your project's structure and technologies. Scanners self-filter based on file presence and applicability.

```yaml
scanners:
  mode: auto
```

**When to use**: Initial documentation generation, exploring a new codebase, or when you want comprehensive coverage without manual configuration.

### 2. Groups Mode

Enable scanners by technology group for targeted scanning of specific language ecosystems.

```yaml
scanners:
  groups:
    - java        # Maven, Gradle, Spring, JAX-RS, JPA, MongoDB, Kafka, RabbitMQ, gRPC
    - python      # pip/Poetry, FastAPI, Flask, SQLAlchemy, Django, Celery, Faust
    - dotnet      # NuGet, ASP.NET Core, Entity Framework, Kafka, event buses, gRPC
    - javascript  # npm, Express.js, NestJS, Next.js, Prisma
    - go          # Go modules, HTTP routers, structs, gRPC
    - php         # Composer, Laravel, Symfony, Eloquent, Doctrine
    - ruby        # Bundler, Rails, Sidekiq
    - messaging   # Message brokers in all languages
    - schema      # GraphQL, Avro, Protobuf, SQL migrations, REST events
```

**When to use**: Multi-language monorepos where you want to focus on specific technology stacks.

### 3. Explicit Mode

Specify exact scanner IDs for fine-grained control.

```yaml
scanners:
  enabled:
    - maven-dependencies
    - spring-rest-api
    - jpa-entities
    - kafka-messaging
```

**When to use**: Production CI/CD pipelines, when you need precise control over scanning behavior, or to optimize scan performance.

**Available Scanner IDs**: See the [Scanner Reference](docs/scanners.md) or run `doc-architect list scanners`.

## Configuration

Create a `docarchitect.yaml` in your project root:

```yaml
project:
  name: "My Microservices"
  version: "1.0.0"

repositories:
  # Single repo (mono-repo mode)
  - name: "monorepo"
    path: "."

  # Or several directories, relative to the project
  # - name: "user-service"
  #   path: "./services/user-service"
  # - name: "order-service"
  #   path: "./services/order-service"

scanners:
  # auto: each scanner decides whether it applies to the project
  mode: auto

  # Or choose scanners by technology
  # groups: [java, python]

  # Or choose them by ID
  # enabled: [maven-dependencies, spring-rest-api]

  # Test code is skipped unless you include it
  includeTestCode: false

  # Replaces the default patterns for test code
  # testCodePatterns: ["**/test/**", "**/*.spec.ts"]

  # Settings for a single scanner, under its ID
  # config:
  #   rest-event-flow:
  #     detectCrudPatterns: false

generators:
  enabled:
    - mermaid
    - markdown
    # - sokrates
  # How webhooks and other REST calls are shown. These are the defaults
  # mermaid:
  #   externalNodes: {enabled: true, defaultName: "External System", nameFromPath: true}
  #   restEventFlows: {enabled: true, style: dashed, includeHttpMethod: true}
  #   crudPatterns: {enabled: true, style: dotted, showSelfLoops: true}

output:
  directory: "./docs/architecture"
  generateIndex: true
  layout: hierarchical    # or flat: all files in one directory
  json:
    enabled: true         # architecture model, used by generate and diff
    path: model.json
  openapi:
    enabled: false        # REST endpoints as OpenAPI 3.0
    path: api/openapi.yaml  # use a .json name for JSON
    # title: "Shop API"   # default: name of the project
    # version: "2.0"      # default: version of the project
    # description: "Public API of the shop"
  asyncapi:
    enabled: false        # Messages of each service as AsyncAPI 3.0
    path: asyncapi        # directory
```

Paths under `json`, `openapi` and `asyncapi` are relative to the output directory.

The OpenAPI export has paths, methods, parameters, and the fields of request and response types in Java, C# and Python.
See [Model and OpenAPI Export](docs/model-export.md) for the structure of both files, [Events Between Services](docs/event-map.md) for messages and AsyncAPI, and [REST Calls in Diagrams](docs/rest-flows.md) for the generator settings.

## Output

```
docs/architecture/
├── index.md                       # Statistics and links to all files
├── model.json                     # Architecture model for generate and diff
├── code.json                      # Classes and how they use each other (C4 level 4), with --code
├── overview/
│   ├── system-context.md          # C4 level 1
│   └── container-diagram.md       # C4 level 2
├── components/
│   ├── component-diagram.md       # C4 level 3
│   └── component-catalog.md       # All components with details
├── dependencies/
│   ├── dependency-graph.md        # Diagram
│   ├── package-dependencies.md    # Dependencies and circles between packages
│   └── dependency-matrix.md       # Table
├── api/
│   ├── api-catalog.md             # REST, GraphQL and gRPC endpoints
│   ├── api-sequence.md            # Sequence diagram
│   └── openapi.yaml               # If output.openapi is enabled
├── data/
│   ├── er-diagram.md              # Entity relationship diagram
│   └── entity-catalog.md          # Entities and fields
├── messaging/
│   ├── message-flow.md            # Diagram of services and their events
│   └── message-catalog.md         # Events, senders and receivers
├── asyncapi/                      # If output.asyncapi is enabled
│   └── order-service.yaml         # One file for each service
└── integration/
    └── sokrates-scope.json        # If the sokrates generator is enabled
```

## CI/CD Integration

Commit a `model.json` from `scan` as the baseline, and compare each change with it:

```yaml
# GitHub Actions example
- name: Check architecture changes
  run: |
    docker run --rm --user "$(id -u):$(id -g)" -v "$PWD:/workspace" ghcr.io/emilholmegaard/doc-architect:latest \
      diff --baseline docs/architecture/model.json \
      --output architecture-changes.md \
      --fail-on significant
```

Exit codes are 0 for success, 1 for changes that need approval and 2 for errors. [Architecture Guard](docs/architecture-guard.md) describes the severities and has a ready-made check for pull requests. Without `--output`, the report goes to standard output.
The model has no machine-specific paths and is sorted, so unchanged code gives an identical file.

For full CI/CD setup with security scanning, see [docs/ci-cd-setup.md](docs/ci-cd-setup.md).

## Code Quality Reports

[![Sokrates Analysis](https://img.shields.io/badge/Sokrates-View%20Report-blue)](https://emilholmegaard.github.io/doc-architect/sokrates/latest/html/)

Weekly automated code analysis is performed using [Sokrates](https://github.com/zeljkoobrenovic/sokrates), a polyglot source code examination tool.

- **[Latest Report](https://emilholmegaard.github.io/doc-architect/sokrates/latest/html/index.html)** - Current week's comprehensive analysis
- **[Report Archive](https://emilholmegaard.github.io/doc-architect/sokrates/archive/)** - Historical reports (last 4 weeks)

Reports include metrics on:

- Code volume and language breakdown
- Duplication analysis
- File/unit size distributions and conditional complexity
- Component decomposition and dependencies
- File age, change frequency, and contributor statistics
- Temporal trends and patterns

The analysis runs automatically every Monday at 2 AM UTC via GitHub Actions and publishes results to GitHub Pages.

## Extending DocArchitect

### Adding a Custom Scanner

1. Implement the `Scanner` interface
2. Register via `META-INF/services/com.docarchitect.core.scanner.Scanner`
3. Package as JAR and mount it in `/app/plugins`

See [docs/extending.md](docs/extending.md) for details.

## Development

```bash
# Build
./mvnw clean package

# Run tests
./mvnw test

# Build Docker image
docker build -t doc-architect .
```

See [docs/testing.md](docs/testing.md) for comprehensive testing guide.

## Logging Configuration

DocArchitect uses Logback for logging with the following defaults:

- **Log Level**: INFO (configurable via `LOGBACK_LEVEL` environment variable)
- **Output**: Standard error, so standard output only has command results
- **Package-specific levels**:
  - Scanners: `SCANNER_LOG_LEVEL` (default: INFO)
  - Generators: `GENERATOR_LOG_LEVEL` (default: INFO)
  - Renderers: `RENDERER_LOG_LEVEL` (default: INFO)

### Adjusting Log Levels

```bash
# Debug logging for everything
doc-architect --verbose scan

# Only errors
doc-architect --quiet scan

# Debug logging for scanners only
docker run --rm --user "$(id -u):$(id -g)" -v "$(pwd):/workspace" \
  -e SCANNER_LOG_LEVEL=DEBUG ghcr.io/emilholmegaard/doc-architect:latest scan

# Maven: Set log level for tests
mvn test -DLOGBACK_LEVEL=DEBUG
```

### Custom Logback Configuration

For advanced logging needs, mount a custom `logback.xml`:

```bash
docker run --rm --user "$(id -u):$(id -g)" -v "$(pwd):/workspace" \
  -v "$(pwd)/logback.xml:/app/logback.xml:ro" ghcr.io/emilholmegaard/doc-architect:latest scan
```

## License

MIT License - see [LICENSE](LICENSE)
