---
id: architecture-overview
title: Architecture Overview
description: Overview of the system architecture and design principles
tags:
  - architecture
  - overview
  - design-principles
---

# Architecture Overview

## System Purpose

DocArchitect is an automated architecture documentation generator that scans source code across multiple languages and technologies to produce comprehensive architectural diagrams, dependency graphs, and API documentation.

## High-Level Architecture

```
┌─────────────────────────────────────────────────────────────────────┐
│                      DocArchitect CLI (Picocli)                     │
│              (init, validate, scan, generate, diff)                 │
└──────────────────────────┬──────────────────────────────────────────┘
                           │
         ┌─────────────────┼─────────────────┐
         ▼                 ▼                 ▼
    ┌─────────────┐  ┌──────────────┐  ┌───────────────┐
    │  Scanners   │  │ Configuration│  │ Output Manager│
    │  (SPI-based)│  │  (YAML)      │  │               │
    └─────────────┘  └──────────────┘  └───────────────┘
         │
         ▼
    ┌─────────────────────────┐
    │ ArchitectureModel       │
    │ (Intermediate Format)   │
    └────────┬────────────────┘
             │
         ┌───┴────┬────────────┐
         ▼        ▼            ▼
    ┌────────┐ ┌────────┐ ┌──────────┐
    │Mermaid │ │Markdown│ │ Sokrates │
    │        │ │        │ │ + custom │
    └────────┘ └────────┘ └──────────┘
         │        │            │
         └────────┼────────────┘
                  ▼
         ┌─────────────────────┐
         │ OutputRenderer      │
         │ (Markdown + Diagrams)
         └─────────────────────┘
```

## Core Components

### 1. CLI Layer (Picocli)

- **Entry point** for all operations
- **Commands**: `init`, `validate`, `scan`, `generate`, `diff`, `list`
- Handles parameter parsing and orchestration
- Supports lightweight CI/CD mode for detecting changes

### 2. Configuration System

- **Format**: YAML (`docarchitect.yaml`)
- **Scope**: Project metadata, repository definitions, scanner selection, output preferences
- **Features**: One or more source directories inside the project

### 3. Scanner Framework (SPI-based)

Plugin architecture using Java ServiceLoader for extensibility:

#### Dependency Scanners

- Maven (pom.xml), Gradle
- npm, pip/Poetry
- NuGet (.csproj), Go modules
- Composer (PHP), Bundler (Ruby)

#### API Scanners

- REST: Spring MVC, JAX-RS, FastAPI, Flask, ASP.NET Core, Express.js, Laravel, Symfony, Rails, Go routers
- GraphQL, gRPC/Protobuf

#### Database Scanners

- ORM/Schema: JPA/Hibernate, SQLAlchemy, Django ORM, Entity Framework, Eloquent, Doctrine, MongoDB (Java)
- SQL migrations

#### Messaging Scanners

- Event Streaming: Kafka, Kafka Streams, RabbitMQ, Celery, Faust, Sidekiq
- Schema Detection: Avro

#### Deployment Scanners

- Docker Compose, Dockerfiles, Kubernetes, Terraform, .NET Aspire
- Services and apps in Java, Kotlin, Python, .NET, Go, JavaScript, PHP and Ruby

#### Structure Scanners

- Spring components, Django apps, .NET projects
- Dependencies between PHP classes
- HTTP clients in Java

### 4. Intermediate Model (ArchitectureModel)

- **Purpose**: Language-agnostic representation of discovered architecture
- **Contents**: Services, dependencies, APIs, data models, message flows, integrations
- **Benefits**: Decouples scanners from generators

### 5. Generator Framework

Transforms the intermediate model into multiple formats:

- **Mermaid**: Flowcharts, dependency graphs, ER diagrams, sequence diagrams
- **Markdown**: Catalogs of components, dependencies, APIs, entities and message flows
- **Sokrates**: Scope file for code metrics

### 6. Output Management

Generates organized documentation structure:

```
docs/architecture/
├── overview/           # C4 Context & Container diagrams
├── components/         # C4 component diagram & catalog
├── dependencies/       # Dependency graphs & matrices
├── api/               # REST, GraphQL, gRPC catalogs
├── data/              # ER diagrams & entity docs
├── messaging/         # Kafka, event flow diagrams
└── integration/       # Sokrates scope
```

### C4 diagrams

| Diagram | Shows |
|---------|-------|
| `overview/system-context.md` | Users, the system, external systems such as payment providers, and those that call a webhook |
| `overview/container-diagram.md` | Services, apps, databases, caches and message brokers, and how they use each other |
| `components/component-diagram.md` | The classes of each service, and the modules of the project that it uses |
| `code.json` | The classes with their fields and methods (C4 level 4), for tools that draw a part of them. Only with `scan --code` |

`model.json` has the evidence: `deployment.traces` says which library, setting or line of code a connection comes from, and `libraryUses` which files
import a library. Zero files means that no import was found, not that the library is unused.

Docker Compose files, Kubernetes manifests, Terraform files and .NET Aspire hosts say best what runs. Without them, DocArchitect uses the frameworks and libraries in the code:
a Spring Boot service with a PostgreSQL driver has a PostgreSQL database. Services are connected by what all languages have in
common: host names and ports in configuration, HTTP clients in code, and topics of messages.

Limits:

- Services with more than 40 parts have a component diagram of their directories. Smaller ones show each part.
- Helm templates are only read after `helm template`. Bicep, CloudFormation and Pulumi aren't read. See [Kubernetes](scanners.md#kubernetes) and
  [Terraform](scanners.md#terraform) for what is read there.
- Addresses that are only known at run time can't be found.
- Without a deployment file, each service with a database driver gets its own database, also if they share one.

Mermaid refuses very large diagrams, so doc-architect shortens them. A dependency graph with more than 400 arrows keeps the relationships between components first, and then the libraries that most components use. A note under the diagram says what is missing and where to find it.

## Design Principles

### 1. **Plugin Architecture**

- **Implementation**: Java SPI (ServiceLoader)
- **Benefit**: Users can add custom scanners without modifying core
- **Deployment**: Mount custom JAR in Docker

### 2. **Multi-Language Support**

- Support for 7 ecosystems (Java, Python, C#/.NET, JavaScript/TypeScript, Go, PHP, Ruby)
- **Strategy**: Language-specific scanner implementations

### 3. **Multi-Diagram Format Support**

- Avoids lock-in to single visualization tool
- **Flexibility**: Intermediate model allows future formats without re-scanning

### 4. **Configuration-Driven**

- Single YAML file controls behavior
- **Advantages**: Version-controlled, reproducible scans, multi-repo support

### 5. **Docker-First Deployment**

- **Benefit**: Runs without language runtime dependencies installed
- **Use case**: CI/CD, developer machines without build tools

### 6. **Incremental Analysis**

- **Diff command**: Detects structural and breaking changes vs. baseline
- **Use case**: CI/CD checks that fail on [changes to the architecture](architecture-guard.md)

## Data Flow

```
1. CLI Parse Config (docarchitect.yaml)
   ↓
2. Resolve Source Directories
   ↓
3. Run Enabled Scanners
   - In priority order, so later scanners can use earlier results
   - Each scanner produces intermediate model contributions
   ↓
4. Merge Scanner Results → ArchitectureModel
   ↓
5. Execute Generators (Mermaid, Markdown, Sokrates)
   ↓
6. Render Output
   - Write Markdown files
   - Embed diagrams
   - Generate index/navigation
   ↓
7. Output to Directory (./docs/architecture or custom)
```

## Extensibility Points

1. **Custom Scanners**: Implement `Scanner` interface, register via SPI
2. **Custom Generators**: Add diagram format handler
3. **Configuration**: Add new YAML properties for custom behavior
4. **Output Renderers**: Customize markdown generation and formatting

## Deployment Model

- **Docker Image**: `ghcr.io/emilholmegaard/doc-architect:latest`
- **Volume Mounts**:
  - `/workspace` - Source code & config
  - `/output` - Generated documentation
- **No Dependencies**: Self-contained; users don't need language runtimes

## Integration Points

- **Sokrates**: Generated scope file for code metrics
- **OpenAPI**: REST API export
- **CI/CD**: Diff command for automated change detection
