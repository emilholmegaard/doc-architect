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
| `spring-components` | Spring Component Scanner | 15 |
| `spring-rest-api` | Spring REST API Scanner | 50 |
| `jaxrs-api` | JAX-RS API Scanner | 50 |
| `jpa-entities` | JPA Entity Scanner | 60 |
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
| `django-apps` | Django App Scanner | 15 |
| `django-orm` | Django ORM Scanner | 61 |
| `fastapi-rest` | FastAPI REST Scanner | 50 |
| `flask-rest` | Flask REST Scanner | 51 |
| `sqlalchemy-entities` | SQLAlchemy Entity Scanner | 60 |
| `celery-tasks` | Celery Task Scanner | 50 |
| `faust-streaming` | Faust Stream Processing Scanner | 65 |

### .NET

Group: `dotnet`

| ID | Scanner | Priority |
|----|---------|----------|
| `nuget-dependencies` | NuGet Dependency Scanner | 10 |
| `dotnet-solution` | .NET Solution Scanner | 12 |
| `aspnetcore-rest` | ASP.NET Core API Scanner | 50 |
| `entity-framework` | Entity Framework Scanner | 60 |
| `grpc-service-dotnet` | gRPC Service Implementation Scanner (.NET) | 55 |
| `dotnet-kafka-messaging` | Kafka Message Flow Scanner (.NET) | 70 |
| `streamiz-kafka` | Streamiz.Kafka.Net Stream Processing Scanner | 75 |

### Go

Group: `go`

| ID | Scanner | Priority |
|----|---------|----------|
| `go-modules` | Go Module Scanner | 10 |
| `go-http-router` | Go HTTP Router Scanner | 50 |
| `go-struct` | Go Struct Scanner | 60 |
| `grpc-service-go` | gRPC Service Implementation Scanner (Go) | 55 |

### Ruby

Group: `ruby`

| ID | Scanner | Priority |
|----|---------|----------|
| `bundler-dependencies` | Bundler Dependency Scanner | 80 |
| `rails-api` | Rails API Scanner | 50 |
| `rails-route` | Rails Route Scanner | 50 |
| `sidekiq-jobs` | Sidekiq Job Scanner | 50 |

### PHP

Group: `php`

| ID | Scanner | Priority |
|----|---------|----------|
| `composer-dependencies` | Composer Dependency Scanner | 10 |
| `php-internal-dependencies` | PHP Internal Dependency Scanner | 70 |
| `laravel-api` | Laravel API Scanner | 50 |
| `symfony-api` | Symfony API Scanner | 50 |
| `eloquent-models` | Eloquent Model Scanner | 60 |
| `doctrine-entities` | Doctrine Entity Scanner | 60 |

### JavaScript and TypeScript

Group: `javascript`

| ID | Scanner | Priority |
|----|---------|----------|
| `npm-dependencies` | npm Dependency Scanner | 10 |
| `express-api` | Express.js API Scanner | 50 |

### Messaging

Group: `messaging`

| ID | Scanner | Priority |
|----|---------|----------|
| `kafka-messaging` | Kafka Message Flow Scanner | 70 |
| `kafka-streams` | Kafka Streams Topology Scanner | 75 |
| `rabbitmq-messaging` | RabbitMQ Message Flow Scanner | 70 |
| `dotnet-kafka-messaging` | Kafka Message Flow Scanner (.NET) | 70 |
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
| `sql-migration` | SQL Migration Scanner | 60 |
| `rest-event-flow` | REST Event Flow Scanner | 150 |
