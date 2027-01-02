package com.docarchitect.core.util;

import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.QualityGap;
import com.docarchitect.core.scanner.ScanContext;
import com.docarchitect.core.scanner.ScanResult;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Finds code that is in the project but that no scanner can read.
 *
 * <p>Without this, "0 endpoints" can mean that a service has no API, or that doc-architect doesn't know its framework.
 * A reader of a diagram can't see the difference.
 */
public final class BlindSpots {

    /** ID of these gaps in the quality report. It isn't the ID of a scanner. */
    public static final String ID = "not-covered";

    private static final int MINIMUM_LANGUAGE_FILES = 3;
    private static final long MAXIMUM_FILE_SIZE = 1_000_000;

    /** Languages without any scanner, by file extension. */
    private static final Map<String, String> LANGUAGES = Map.ofEntries(
        Map.entry("swift", "Swift"), Map.entry("scala", "Scala"), Map.entry("dart", "Dart"),
        Map.entry("erl", "Erlang"), Map.entry("clj", "Clojure"),
        Map.entry("groovy", "Groovy"), Map.entry("c", "C"), Map.entry("cc", "C++"), Map.entry("cpp", "C++"),
        Map.entry("fs", "F#"), Map.entry("vb", "Visual Basic"), Map.entry("pl", "Perl"), Map.entry("lua", "Lua"),
        Map.entry("m", "Objective-C"), Map.entry("cbl", "COBOL"), Map.entry("cob", "COBOL"), Map.entry("zig", "Zig"));

    private static final Set<String> JAVASCRIPT = Set.of("js", "jsx", "ts", "tsx", "mjs", "cjs", "mts");
    private static final Set<String> JVM = Set.of("java", "kt");

    /**
     * Code of a technology that no scanner reads.
     *
     * @param name name for the reader
     * @param missing what is missing in the result
     * @param extensions file extensions
     * @param marks a file with one of these texts uses the technology; empty for all files
     */
    private record Technology(String name, String missing, Set<String> extensions, List<String> marks) {
    }

    private static final List<Technology> UNREAD = List.of(
        new Technology("Fastify", "endpoints", JAVASCRIPT, List.of("from 'fastify'", "from \"fastify\"", "require('fastify')", "require(\"fastify\")")),
        new Technology("Koa", "endpoints", JAVASCRIPT, List.of("@koa/router", "koa-router")),
        new Technology("Hono", "endpoints", JAVASCRIPT, List.of("from 'hono'", "from \"hono\"")),
        new Technology("tRPC", "endpoints", JAVASCRIPT, List.of("@trpc/server")),
        new Technology("Mongoose or Sequelize", "data entities", JAVASCRIPT, List.of("mongoose.Schema", "sequelize.define")),
        new Technology("Kafka, RabbitMQ or BullMQ in JavaScript", "message flows", JAVASCRIPT,
            List.of("kafkajs", "amqplib", "bullmq")),
        new Technology("Ktor", "endpoints", Set.of("kt"), List.of("io.ktor.server.routing")),
        new Technology("Vert.x", "endpoints", JVM, List.of("io.vertx.ext.web.Router")),
        new Technology("Javalin", "endpoints", JVM, List.of("io.javalin")),
        new Technology("Spring functional routes", "endpoints", JVM, List.of("RouterFunctions", "coRouter {")),
        new Technology("JPA in Kotlin", "data entities", Set.of("kt"), List.of("persistence.Entity", "persistence.*")),
        new Technology("Kafka in Go", "message flows", Set.of("go"),
            List.of("segmentio/kafka-go", "IBM/sarama", "Shopify/sarama", "confluent-kafka-go", "twmb/franz-go")),
        new Technology("RabbitMQ or NATS in Go", "message flows", Set.of("go"), List.of("amqp091-go", "streadway/amqp", "nats-io/nats.go")),
        new Technology("RabbitMQ in Python", "message flows", Set.of("py"), List.of("import pika", "aio_pika")),
        new Technology("aiohttp, Tornado or Starlette", "endpoints", Set.of("py"),
            List.of("aiohttp import web", "tornado.web", "from starlette.routing")),
        new Technology("RabbitMQ in PHP", "message flows", Set.of("php"), List.of("PhpAmqpLib")),
        new Technology("Slim", "endpoints", Set.of("php"), List.of("Slim\\Factory\\AppFactory")),
        new Technology("Sinatra", "endpoints", Set.of("rb"), List.of("Sinatra::Base", "require 'sinatra'")),
        new Technology("FastEndpoints or Ardalis endpoints", "endpoints", Set.of("cs"), List.of("using FastEndpoints", "EndpointBaseAsync")),
        new Technology("Terraform", "resources", Set.of("tf"), List.of()),
        new Technology("Bicep", "resources", Set.of("bicep"), List.of()),
        new Technology("Helm templates", "resources", Set.of("yaml", "yml", "tpl"), List.of("{{ .Values", "{{- .Values", "{{ include", "{{- include"))
    );

    /** Languages with endpoint scanners, and code that only programs with an API have. */
    private static final List<Technology> READ = List.of(
        new Technology("Go", "endpoints", Set.of("go"),
            List.of("gin-gonic/gin", "labstack/echo", "go-chi/chi", "gorilla/mux", "gofiber/fiber", "http.ListenAndServe")),
        new Technology("Java or Kotlin", "endpoints", JVM,
            List.of("@RestController", "ws.rs.Path", "io.micronaut.http.annotation.Controller")),
        new Technology("C#", "endpoints", Set.of("cs"), List.of("[ApiController]", ".MapGet(", ".MapPost(")),
        new Technology("Python", "endpoints", Set.of("py"), List.of("from fastapi import", "from flask import", "rest_framework.views")),
        new Technology("JavaScript or TypeScript", "endpoints", JAVASCRIPT,
            List.of("from 'express'", "from \"express\"", "require('express')", "require(\"express\")", "@Controller(", "NextApiRequest", "NextRequest")),
        new Technology("PHP", "endpoints", Set.of("php"), List.of("Route::get(", "Route::post(", "#[Route(")),
        new Technology("Ruby", "endpoints", Set.of("rb"), List.of("Rails.application.routes.draw")),
        new Technology("Rust", "endpoints", Set.of("rs"), List.of("actix_web", "use axum", "rocket::", "warp::Filter")),
        new Technology("Elixir", "endpoints", Set.of("ex"), List.of("use Phoenix.Router", "Plug.Router"))
    );

    /** IDs of the scanners that find the endpoints of a language. */
    private static final Map<String, Set<String>> ENDPOINT_SCANNERS = Map.of(
        "Go", Set.of("go-http-router"),
        "Java or Kotlin", Set.of("spring-rest-api", "jaxrs-api", "micronaut-api", "kotlin-spring-api"),
        "C#", Set.of("aspnetcore-rest"),
        "Python", Set.of("fastapi-rest", "flask-rest", "django-apps"),
        "JavaScript or TypeScript", Set.of("express-api", "nestjs-api", "nextjs-api"),
        "PHP", Set.of("laravel-api", "symfony-api"),
        "Ruby", Set.of("rails-api", "rails-route"),
        "Rust", Set.of("rust-api"),
        "Elixir", Set.of("phoenix-api"));

    private BlindSpots() {
        // Utility class
    }

    /**
     * Finds what the scanners could not read.
     *
     * @param results scan results by scanner ID
     * @param context scan context
     * @return one gap for each language or framework
     */
    public static List<QualityGap> find(Map<String, ScanResult> results, ScanContext context) {
        Map<String, Integer> languages = new LinkedHashMap<>();
        Map<Technology, Integer> technologies = new LinkedHashMap<>();
        List<Technology> missingEndpoints = READ.stream()
            .filter(language -> endpoints(results, language).findAny().isEmpty()).toList();
        List<Technology> candidates = Stream.concat(UNREAD.stream(), missingEndpoints.stream()).toList();

        for (Path file : context.findFiles("**/*").sorted().toList()) {
            String extension = FileUtils.getExtension(file);
            if (LANGUAGES.containsKey(extension)) {
                languages.merge(LANGUAGES.get(extension), 1, Integer::sum);
            }
            List<Technology> possible = candidates.stream()
                .filter(technology -> technology.extensions().contains(extension)).toList();
            if (!possible.isEmpty()) {
                String content = read(file);
                possible.stream()
                    .filter(technology -> technology.marks().isEmpty() || technology.marks().stream().anyMatch(content::contains))
                    .forEach(technology -> technologies.merge(technology, 1, Integer::sum));
            }
        }

        List<QualityGap> gaps = new ArrayList<>();
        languages.entrySet().stream()
            .filter(language -> language.getValue() >= MINIMUM_LANGUAGE_FILES)
            .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
            .forEach(language -> gaps.add(QualityGap.warning(ID, language.getValue() + " " + language.getKey()
                + " files are not in the result. There is no scanner for " + language.getKey() + ".")));
        candidates.stream().filter(technologies::containsKey).forEach(technology -> {
            String files = technologies.get(technology) == 1 ? "1 file" : technologies.get(technology) + " files";
            gaps.add(QualityGap.warning(ID, UNREAD.contains(technology)
                ? technology.name() + " (" + files + "): " + technology.missing()
                    + " are not in the result, because there is no scanner for it."
                : technology.name() + ": " + files + (files.startsWith("1 ") ? " looks" : " look") + " like an API, but no endpoints were found."));
        });
        return gaps;
    }

    private static Stream<ApiEndpoint> endpoints(Map<String, ScanResult> results, Technology language) {
        return ENDPOINT_SCANNERS.get(language.name()).stream().map(results::get).filter(Objects::nonNull)
            .flatMap(result -> result.apiEndpoints().stream());
    }

    private static String read(Path file) {
        try {
            return Files.size(file) > MAXIMUM_FILE_SIZE ? ""
                : new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    /**
     * Returns the messages about code that no scanner can read.
     *
     * @param gaps gaps of a quality report
     * @return messages
     */
    public static List<String> messages(List<QualityGap> gaps) {
        return gaps.stream().filter(gap -> ID.equals(gap.scannerId())).map(QualityGap::message)
            .collect(Collectors.toUnmodifiableList());
    }
}
