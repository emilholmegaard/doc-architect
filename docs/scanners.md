---
id: scanners
title: Scanner Reference
description: IDs, groups and settings of all scanners
tags:
  - scanners
  - configuration
---

# Scanner Reference

Use a group name in `scanners.groups` or a scanner ID in `scanners.enabled` in `docarchitect.yaml`.
A scanner only runs if the project has files it can read. `doc-architect list scanners` prints the same IDs.

Scanners with a lower priority number run first, so later ones can use their results.

## Test code

Scanners skip test code by default, so test doubles and sample payloads don't end up in the documentation.
Test code is recognized by its path inside the repository, for example `src/test/`, `tests/`, `*Test.java`, `*_test.go` and `*.spec.ts`.

```yaml
scanners:
  includeTestCode: true                # scan everything
  # or
  testCodePatterns: ["**/fixtures/**"] # replaces the default patterns
```

Directories that never hold a project's own code, such as `node_modules`, `target`, `venv` and `.git`, are always skipped.

## Code that isn't read

No tool knows every framework. If a project has code that no scanner reads, the result says so, for example
"Fastify (24 files): endpoints are not in the result, because there is no scanner for it" or "Go: 40 files look like an API, but no endpoints were
found". The messages are in the output of `scan`, in `index.md` under Known Gaps, and in the answer of `architecture_overview` in the
[MCP server](ai-assistants.md).

What is read today:

| Language | Services | Endpoints | Data entities | Messages | Calls to other services |
|----------|----------|-----------|---------------|----------|-------------------------|
| Java | yes | Spring, JAX-RS, Micronaut, gRPC | JPA, Spring Data MongoDB | Kafka, RabbitMQ | yes |
| Kotlin | yes | Spring, Micronaut | JPA | no | no |
| C# | yes | ASP.NET Core controllers, minimal APIs, Razor Pages, gRPC | Entity Framework with migrations, MongoDB driver | Kafka, event bus | .NET Aspire, and URLs with the name of a service |
| Go | yes | Gin, Echo, Chi, Gorilla Mux, Fiber, net/http, gRPC | GORM, XORM, sqlx, ent, MongoDB driver | no | URLs with the name of a service |
| Python | yes | FastAPI, Flask, Django REST | Django, SQLAlchemy, SQLModel, Alembic, Peewee, Tortoise, MongoEngine, Beanie, PyMongo | Celery, Faust | URLs with the name of a service |
| PHP | yes | Laravel, Symfony | Eloquent, Doctrine, Laravel migrations | no | URLs with the name of a service |
| Ruby | yes | Rails | Rails schema and models | Sidekiq | URLs with the name of a service |
| JavaScript, TypeScript | yes | Express, NestJS, Next.js | Prisma, TypeORM, MikroORM, Drizzle, Sequelize, Knex, Mongoose, MongoDB driver | no | URLs with the name of a service |
| Rust | yes | Actix Web, Axum, Rocket | Diesel | no | URLs with the name of a service |
| Elixir | yes | Phoenix | Ecto | no | URLs with the name of a service |
| Swift, Scala, Dart and others | no | no | no | no | no |

Settings in Docker Compose, Kubernetes, `.env` files, `ENV` lines of a Dockerfile and mounted files such as `nginx.conf` show the connections
for every language. So do defaults in code, such as `process.env.CART_HOST || 'cart'`.

Liquibase changelogs in XML, YAML and JSON are read for every language, as are SQL migrations.

Every table and collection has its columns, primary key, unique keys and other indexes, references, and the file that defines it (`source`).
Documents inside documents, owned types and embeddable classes are fields with `fields` of their own. MongoDB collections without a schema have
the fields that the code writes or searches. Entity Framework keeps a snapshot of the database next to its migrations, which goes before the
classes, because it also has the tables of libraries such as ASP.NET Core Identity.

[ADR-030](adrs/030-routes-and-blind-spots.md) and [ADR-031](adrs/031-measure-with-open-source-systems.md) explain the choices. The
[benchmark](https://github.com/emilholmegaard/doc-architect/tree/main/benchmark) measures the result with twelve open source systems.

Tables from SQL files are the ones that are left after all files of a directory have run in order, so later changes count. An
exported schema, such as the result of `pg_dump --schema-only`, works too. A table that is in SQL and in code is shown once.

## Package dependencies

Six scanners read the imports in Java, Python, C#, Go, JavaScript/TypeScript and PHP, and report which packages use each other.
Libraries are left out. The result is in `dependencies/package-dependencies.md`, with circular dependencies at the top.

| Language | What counts as a package |
|----------|--------------------------|
| Java, C# | The package or namespace |
| Go, PHP | The directory |
| Python | The directory. Files in the source root and in top-level packages count on their own, such as `app/models` |
| JavaScript, TypeScript | The directory. Files directly in `src` or the project count on their own. Path aliases come from `tsconfig.json` |

Packages that use each other directly have a table of their own. It shows how many files use the other package in each direction, and
names files of the weaker direction, because those are usually the easiest to change. In the diagrams, these packages have a red arrow with two heads. The
C4 component diagram does the same for the parts of a service.

Packages are named `module:package`, for example `backend:app/core`, where the module is the directory of the build file (in .NET, the project name).
[ADR-021](adrs/021-package-level-dependencies.md) explains the choices.

## What runs

The [C4 diagrams](architecture-overview.md#c4-diagrams) show what runs when the system is deployed. Each technology has a scanner that finds its
services and apps, and four more read Docker Compose files, Kubernetes manifests, Terraform files and .NET Aspire hosts. All of them report the same kind of facts.
DocArchitect then connects the services, so a call from a .NET service to a Java service is found like any other.
To support another technology, add a scanner that extends `AbstractServiceScanner`.
[ADR-029](adrs/029-deployment-model.md) explains the choices.

A foreign key is shown once, from the table that has it, also if the code describes it from both sides. If migrations and code have the
same tables, the migrations decide.

If you choose groups, include `deployment` to read Docker Compose files, Kubernetes manifests and Terraform files.

### Laravel

Most Laravel projects have no Docker Compose file or manifest, so their configuration says what runs.

| What is read | What it is used for |
|--------------|---------------------|
| `config/database.php` | Databases. Connections to the same host are one database. Laravel's standard connections only count if the code uses them |
| Settings for the cache, sessions, queues and broadcasts, and Laravel Horizon | Redis and other servers |
| `config/filesystems.php` and `config/mail.php` | Amazon S3, SFTP servers and mail services |
| Other files in `config/`, and addresses in PHP files that use an HTTP client | External systems, named after their domain. If only the environment has the address, they have the name in the configuration |
| Laravel Horizon or queued jobs, `routes/console.php`, Laravel Reverb | Queue workers, the scheduler and the websocket server |

- The application's own domains are left out. They come from `APP_URL`, the sender of its mail, and the pages that other systems send
  users back to, such as `success_url`.
- Values come from the defaults in the code and from `.env.example`. `.env` isn't read, because it has secrets.
- Queue workers and the scheduler have the same code as the application. The diagram only shows their main database and the servers
  for queues, and not each external system again.
- If a Compose file or manifest declares the same database, it is shown once. If it starts the code more than once, it also says
  which processes there are.

### Kubernetes

| What is read | What it is used for |
|--------------|---------------------|
| Deployments, StatefulSets, DaemonSets, CronJobs, Pods, Argo Rollouts, Knative Services | What runs. Jobs run once, so they are left out |
| Services | The names that other workloads use |
| Environment variables, arguments, ConfigMaps and Secrets | Connections, if a value has the name of a Service as a host |
| Ingresses, HTTPRoutes, Istio VirtualServices, OpenShift Routes, and Services of type `LoadBalancer` or `NodePort` | What users can reach |
| Resources of operators for PostgreSQL, Kafka, RabbitMQ, Redis, MongoDB and Elasticsearch | Databases and brokers |

- Kustomize overlays are merged with their base by name. Prefixes and suffixes aren't added.
- Workloads that are also in a Docker Compose file are shown once, also if their names differ.
- A ConfigMap that several workloads load as a whole doesn't say which of them uses an address. The code in the directory with the
  name of the workload does: only settings that it reads count. Without that code, the ConfigMap is skipped.
- Only `stringData` of Secrets is read, and only to find host names. No values are written to the output.
- Helm templates are skipped, because they aren't valid YAML. Save the output of `helm template` in the project to include it.

### Terraform

Files of Terraform and OpenTofu are read, for AWS, Azure and Google Cloud.

| What is read | What it is used for |
|--------------|---------------------|
| Databases, caches, queues, topics, storage, and modules of the Terraform registry that create them | Databases and brokers, with the product |
| Amazon ECS, App Runner and Lambda, Google Cloud Run and Functions, Azure Container Apps, App Service and Functions, Kubernetes workloads | What runs. The code of a function is found if it is in the project |
| Settings of a service, through variables, outputs, local modules, secrets and parameters | Connections, if a setting has the address of a database, queue or other service |
| Event source mappings, subscriptions and triggers | Connections between a queue and the code that reads it |
| Load balancers, ingress settings and public access | What users can reach |

- Nothing is run and no cloud is contacted. Values that are only known there are left out, such as the environment in `${var.env}-orders`.
- Access rights don't count as a connection, because they are often wider than what the code uses.
- The same resource for several environments is shown once. If a Compose file or manifest has the same kind of database, and each has only one,
  it is shown once too.
- Logs, the state of Terraform, resources of build pipelines, and queues for failed messages are left out. So are directories with tests and examples.

## Settings

Put settings for one scanner under its ID in `scanners.config`.

| Scanner | Setting | Default | Purpose |
|---------|---------|---------|---------|
| `rest-event-flow` | `detectCrudPatterns` | `true` | Report resources with create, read, update and delete endpoints as flows |
| `graphql-schema` | `maxFileSizeBytes` | `5000000` | Skip larger schema files |
| `graphql-schema` | `maxSchemaLines` | `50000` | Skip longer schema files |

## Groups

### Java

Group: `java`

| ID | Scanner | Priority |
|----|---------|----------|
| `maven-dependencies` | Maven Dependency Scanner | 10 |
| `gradle-dependencies` | Gradle Dependency Scanner | 10 |
| `java-services` | Java Service Scanner | 80 |
| `java-package-dependencies` | Java Package Dependency Scanner | 80 |
| `java-api-schemas` | Java API Schema Scanner | 85 |
| `spring-components` | Spring Component Scanner | 15 |
| `spring-rest-api` | Spring REST API Scanner | 50 |
| `jaxrs-api` | JAX-RS API Scanner | 50 |
| `micronaut-api` | Micronaut API Scanner | 50 |
| `kotlin-spring-api` | Kotlin Spring API Scanner | 50 |
| `jpa-entities` | JPA Entity Scanner | 60 |
| `kotlin-jpa` | Kotlin JPA Scanner | 60 |
| `mongodb` | MongoDB Scanner | 61 |
| `java-http-client` | Java HTTP Client Scanner | 60 |
| `grpc-service` | gRPC Service Implementation Scanner | 55 |
| `kafka-messaging` | Kafka Message Flow Scanner | 70 |
| `kafka-streams` | Kafka Streams Topology Scanner | 75 |
| `rabbitmq-messaging` | RabbitMQ Message Flow Scanner | 70 |

### Python

Group: `python`

| ID | Scanner | Priority |
|----|---------|----------|
| `pip-poetry-dependencies` | Pip/Poetry Dependency Scanner | 10 |
| `python-services` | Python Service Scanner | 80 |
| `python-package-dependencies` | Python Package Dependency Scanner | 80 |
| `python-api-schemas` | Python API Schema Scanner | 85 |
| `django-apps` | Django App Scanner | 15 |
| `django-rest` | Django Route Scanner | 50 |
| `django-orm` | Django ORM Scanner | 61 |
| `fastapi-rest` | FastAPI REST Scanner | 50 |
| `flask-rest` | Flask REST Scanner | 51 |
| `sqlalchemy-entities` | SQLAlchemy Entity Scanner | 60 |
| `alembic-migration` | Alembic Migration Scanner | 61 |
| `python-models` | Python Model Scanner | 55 |
| `pymongo` | PyMongo Scanner | 55 |
| `celery-tasks` | Celery Task Scanner | 50 |
| `faust-streaming` | Faust Stream Processing Scanner | 65 |

### .NET

Group: `dotnet`

| ID | Scanner | Priority |
|----|---------|----------|
| `nuget-dependencies` | NuGet Dependency Scanner | 15 |
| `dotnet-services` | .NET Service Scanner | 80 |
| `dotnet-namespace-dependencies` | .NET Namespace Dependency Scanner | 80 |
| `dotnet-api-schemas` | .NET API Schema Scanner | 85 |
| `dotnet-aspire` | .NET Aspire Scanner | 90 |
| `dotnet-solution` | .NET Solution Scanner | 12 |
| `aspnetcore-rest` | ASP.NET Core API Scanner | 50 |
| `entity-framework` | Entity Framework Scanner | 60 |
| `dotnet-mongodb` | C# MongoDB Scanner | 55 |
| `grpc-service-dotnet` | gRPC Service Implementation Scanner (.NET) | 55 |
| `dotnet-kafka-messaging` | Kafka Message Flow Scanner (.NET) | 70 |
| `dotnet-event-bus` | .NET Event Bus Scanner | 70 |
| `streamiz-kafka` | Streamiz.Kafka.Net Stream Processing Scanner | 75 |

### Go

Group: `go`

| ID | Scanner | Priority |
|----|---------|----------|
| `go-modules` | Go Module Scanner | 10 |
| `go-services` | Go Service Scanner | 80 |
| `go-package-dependencies` | Go Package Dependency Scanner | 80 |
| `go-http-router` | Go HTTP Router Scanner | 50 |
| `go-struct` | Go Struct Scanner | 60 |
| `go-mongodb` | Go MongoDB Scanner | 55 |
| `ent-schema` | Ent Schema Scanner | 55 |
| `grpc-service-go` | gRPC Service Implementation Scanner (Go) | 55 |

### Ruby

Group: `ruby`

| ID | Scanner | Priority |
|----|---------|----------|
| `bundler-dependencies` | Bundler Dependency Scanner | 80 |
| `ruby-services` | Ruby Service Scanner | 80 |
| `rails-api` | Rails API Scanner | 50 |
| `rails-route` | Rails Route Scanner | 50 |
| `rails-schema` | Rails Schema Scanner | 55 |
| `sidekiq-jobs` | Sidekiq Job Scanner | 50 |

### PHP

Group: `php`

| ID | Scanner | Priority |
|----|---------|----------|
| `composer-dependencies` | Composer Dependency Scanner | 10 |
| `php-services` | PHP Service Scanner | 80 |
| `php-package-dependencies` | PHP Package Dependency Scanner | 80 |
| `laravel-deployment` | Laravel Deployment Scanner | 92 |
| `php-internal-dependencies` | PHP Internal Dependency Scanner | 70 |
| `laravel-api` | Laravel API Scanner | 50 |
| `symfony-api` | Symfony API Scanner | 50 |
| `eloquent-models` | Eloquent Model Scanner | 60 |
| `laravel-migration` | Laravel Migration Scanner | 61 |
| `doctrine-entities` | Doctrine Entity Scanner | 60 |

### JavaScript and TypeScript

Group: `javascript`

| ID | Scanner | Priority |
|----|---------|----------|
| `npm-dependencies` | npm Dependency Scanner | 10 |
| `javascript-services` | JavaScript Service Scanner | 80 |
| `javascript-package-dependencies` | JavaScript/TypeScript Package Dependency Scanner | 80 |
| `express-api` | Express.js API Scanner | 50 |
| `nestjs-api` | NestJS API Scanner | 55 |
| `nextjs-api` | Next.js API Scanner | 55 |
| `prisma-schema` | Prisma Schema Scanner | 55 |
| `typescript-entities` | TypeScript Entity Scanner | 55 |
| `mongoose` | Mongoose Scanner | 55 |
| `sequelize` | Sequelize Scanner | 55 |
| `knex-migration` | Knex Migration Scanner | 61 |
| `mongodb-collections` | MongoDB Collection Scanner | 55 |

### Rust

Group: `rust`

| ID | Scanner | Priority |
|----|---------|----------|
| `cargo-dependencies` | Cargo Dependency Scanner | 10 |
| `rust-services` | Rust Service Scanner | 80 |
| `rust-api` | Rust API Scanner | 55 |
| `diesel-schema` | Diesel Schema Scanner | 55 |

### Elixir

Group: `elixir`

| ID | Scanner | Priority |
|----|---------|----------|
| `mix-dependencies` | Mix Dependency Scanner | 10 |
| `elixir-services` | Elixir Service Scanner | 80 |
| `phoenix-api` | Phoenix API Scanner | 55 |
| `ecto-schemas` | Ecto Schema Scanner | 55 |

### Messaging

Group: `messaging`

| ID | Scanner | Priority |
|----|---------|----------|
| `kafka-messaging` | Kafka Message Flow Scanner | 70 |
| `kafka-streams` | Kafka Streams Topology Scanner | 75 |
| `rabbitmq-messaging` | RabbitMQ Message Flow Scanner | 70 |
| `dotnet-kafka-messaging` | Kafka Message Flow Scanner (.NET) | 70 |
| `dotnet-event-bus` | .NET Event Bus Scanner | 70 |
| `streamiz-kafka` | Streamiz.Kafka.Net Stream Processing Scanner | 75 |
| `celery-tasks` | Celery Task Scanner | 50 |
| `faust-streaming` | Faust Stream Processing Scanner | 65 |
| `sidekiq-jobs` | Sidekiq Job Scanner | 50 |

### Schemas

Group: `schema`

| ID | Scanner | Priority |
|----|---------|----------|
| `graphql-schema` | GraphQL Schema Scanner | 60 |
| `avro-schema` | Avro Schema Scanner | 70 |
| `protobuf-schema` | Protobuf Schema Scanner | 60 |
| `liquibase` | Liquibase Changelog Scanner | 60 |
| `sql-migration` | SQL Migration Scanner | 60 |
| `rest-event-flow` | REST Event Flow Scanner | 150 |

### Deployment

Group: `deployment`

| ID | Scanner | Priority |
|----|---------|----------|
| `docker` | Docker Scanner | 90 |
| `kubernetes` | Kubernetes Scanner | 91 |
| `terraform` | Terraform Scanner | 92 |
| `dotnet-aspire` | .NET Aspire Scanner | 90 |
