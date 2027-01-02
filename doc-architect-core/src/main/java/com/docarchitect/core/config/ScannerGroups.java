package com.docarchitect.core.config;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Defines technology groups for scanner auto-configuration.
 *
 * <p>Groups allow users to enable multiple related scanners with a single configuration:</p>
 * <pre>{@code
 * scanners:
 *   groups:
 *     - java
 *     - messaging
 * }</pre>
 *
 * @since 1.0.0
 */
public final class ScannerGroups {

    private ScannerGroups() {
        // Utility class
    }

    /**
     * Map of group names to scanner IDs.
     */
    public static final Map<String, List<String>> GROUPS = Map.ofEntries(
        // Java/JVM ecosystem
        Map.entry("java", List.of(
            "maven-dependencies",
            "java-services",
            "gradle-dependencies",
            "java-package-dependencies",
            "java-api-schemas",
            "spring-components",
            "spring-rest-api",
            "jaxrs-api",
            "micronaut-api",
            "kotlin-spring-api",
            "jpa-entities",
            "kotlin-jpa",
            "mongodb",
            "java-http-client",
            "grpc-service",
            "kafka-messaging",
            "kafka-streams",
            "rabbitmq-messaging"
        )),

        // Python ecosystem
        Map.entry("python", List.of(
            "pip-poetry-dependencies",
            "python-services",
            "python-package-dependencies",
            "python-api-schemas",
            "django-apps",
            "django-rest",
            "django-orm",
            "fastapi-rest",
            "flask-rest",
            "sqlalchemy-entities",
            "alembic-migration",
            "python-models",
            "pymongo",
            "celery-tasks",
            "faust-streaming"
        )),

        // .NET ecosystem
        Map.entry("dotnet", List.of(
            "nuget-dependencies",
            "dotnet-services",
            "dotnet-aspire",
            "dotnet-namespace-dependencies",
            "dotnet-api-schemas",
            "dotnet-solution",
            "aspnetcore-rest",
            "entity-framework",
            "dotnet-mongodb",
            "grpc-service-dotnet",
            "dotnet-kafka-messaging",
            "dotnet-event-bus",
            "streamiz-kafka"
        )),

        // Go ecosystem
        Map.entry("go", List.of(
            "go-modules",
            "go-services",
            "go-package-dependencies",
            "go-http-router",
            "go-struct",
            "go-mongodb",
            "ent-schema",
            "grpc-service-go"
        )),

        // Ruby ecosystem
        Map.entry("ruby", List.of(
            "bundler-dependencies",
            "ruby-services",
            "rails-api",
            "rails-route",
            "rails-schema",
            "sidekiq-jobs"
        )),

        // PHP ecosystem
        Map.entry("php", List.of(
            "composer-dependencies",
            "php-services",
            "php-package-dependencies",
            "laravel-deployment",
            "php-internal-dependencies",
            "laravel-api",
            "symfony-api",
            "eloquent-models",
            "laravel-migration",
            "doctrine-entities"
        )),

        // JavaScript/TypeScript ecosystem
        Map.entry("javascript", List.of(
            "npm-dependencies",
            "javascript-services",
            "javascript-package-dependencies",
            "express-api",
            "nestjs-api",
            "nextjs-api",
            "prisma-schema",
            "typescript-entities",
            "mongoose",
            "sequelize",
            "knex-migration",
            "mongodb-collections"
        )),

        // Rust ecosystem
        Map.entry("rust", List.of(
            "cargo-dependencies",
            "rust-services",
            "rust-api",
            "diesel-schema"
        )),

        // Elixir ecosystem
        Map.entry("elixir", List.of(
            "mix-dependencies",
            "elixir-services",
            "phoenix-api",
            "ecto-schemas"
        )),

        // Messaging (cross-language)
        Map.entry("messaging", List.of(
            "kafka-messaging",
            "kafka-streams",
            "rabbitmq-messaging",
            "dotnet-kafka-messaging",
            "dotnet-event-bus",
            "streamiz-kafka",
            "celery-tasks",
            "faust-streaming",
            "sidekiq-jobs"
        )),

        // Schema definitions (cross-language)
        Map.entry("schema", List.of(
            "graphql-schema",
            "avro-schema",
            "protobuf-schema",
            "liquibase",
            "sql-migration",
            "rest-event-flow"
        )),

        // What runs in production or development (cross-language)
        Map.entry("deployment", List.of(
            "docker",
            "kubernetes",
            "terraform",
            "dotnet-aspire"
        ))
    );

    /**
     * Get all scanner IDs for the specified groups.
     *
     * @param groupNames names of groups to expand
     * @return set of scanner IDs from all specified groups
     */
    public static Set<String> getScannersForGroups(List<String> groupNames) {
        return groupNames.stream()
            .filter(GROUPS::containsKey)
            .flatMap(group -> GROUPS.get(group).stream())
            .collect(Collectors.toSet());
    }

    /**
     * Check if a scanner belongs to any of the specified groups.
     *
     * @param scannerId scanner ID to check
     * @param groupNames group names to check
     * @return true if scanner is in any of the groups
     */
    public static boolean isInGroups(String scannerId, List<String> groupNames) {
        return groupNames.stream()
            .filter(GROUPS::containsKey)
            .flatMap(group -> GROUPS.get(group).stream())
            .anyMatch(id -> id.equals(scannerId));
    }

    /**
     * Get all available group names.
     *
     * @return set of group names
     */
    public static Set<String> getAvailableGroups() {
        return GROUPS.keySet();
    }
}
