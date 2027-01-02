package com.docarchitect.core.scanner.deployment;

import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.model.DataEntity;
import com.docarchitect.core.model.Dependency;
import com.docarchitect.core.model.Deployment;
import com.docarchitect.core.model.MessageFlow;
import com.docarchitect.core.model.Relationship;
import com.docarchitect.core.scanner.ComponentReferences;
import com.docarchitect.core.scanner.DeploymentFacts;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.Scanner;
import com.docarchitect.core.scanner.ScannerTestBase;
import com.docarchitect.core.scanner.ServiceDirectories;
import org.junit.jupiter.api.Test;

import com.docarchitect.core.model.Trace;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs all scanners on small projects, because the connections come from the facts of several scanners.
 */
class DeploymentBuilderTest extends ScannerTestBase {

    private static final String SPRING_APP = """
        package shop;
        import org.springframework.boot.SpringApplication;
        import org.springframework.boot.autoconfigure.SpringBootApplication;
        @SpringBootApplication
        public class App { public static void main(String[] args) { SpringApplication.run(App.class, args); } }
        """;

    private Deployment deployment() {
        return deployment(Map.of());
    }

    private Deployment deployment(Map<Path, String> repositories) {
        List<Component> components = new ArrayList<>();
        List<Relationship> relationships = new ArrayList<>();
        List<Dependency> dependencies = new ArrayList<>();
        List<MessageFlow> flows = new ArrayList<>();
        List<ApiEndpoint> endpoints = new ArrayList<>();
        List<DeploymentFacts> facts = new ArrayList<>();
        List<DataEntity> entities = new ArrayList<>();
        ServiceLoader.load(Scanner.class).stream().map(ServiceLoader.Provider::get).filter(scanner -> scanner.appliesTo(context))
            .forEach(scanner -> {
                ScanResult result = scanner.scan(context);
                result.components().stream().map(this::withRelativePath).forEach(components::add);
                relationships.addAll(result.relationships());
                dependencies.addAll(result.dependencies());
                flows.addAll(result.messageFlows());
                endpoints.addAll(result.apiEndpoints());
                facts.add(result.deployment());
                entities.addAll(result.dataEntities());
            });
        ComponentReferences references = new ComponentReferences(components);
        endpoints.replaceAll(references::link);
        ServiceDirectories directories = new ServiceDirectories(tempDir, repositories, components);
        return DeploymentBuilder.build(context, directories, "Shop", facts, components, relationships, dependencies,
            directories.addServices(flows), endpoints, entities);
    }

    private Component withRelativePath(Component component) {
        String path = component.repository();
        return path == null || !Path.of(path).isAbsolute() ? component : new Component(component.id(), component.name(),
            component.type(), component.description(), component.technology(),
            tempDir.relativize(Path.of(path)).toString(), component.metadata());
    }

    private static List<String> containers(Deployment deployment) {
        return deployment.containers().stream()
            .map(container -> container.name() + ": " + container.type() + " " + container.technology()).toList();
    }

    private static List<String> connections(Deployment deployment) {
        return deployment.relationships().stream().map(relationship ->
            relationship.sourceId() + " " + relationship.type() + " " + relationship.targetId()).toList();
    }

    private static String pom(String name, String... artifacts) {
        StringBuilder dependencies = new StringBuilder();
        for (String artifact : artifacts) {
            String[] parts = artifact.split(":");
            dependencies.append("<dependency><groupId>").append(parts[0]).append("</groupId><artifactId>").append(parts[1])
                .append("</artifactId><version>1</version></dependency>");
        }
        return "<project><modelVersion>4.0.0</modelVersion><groupId>shop</groupId><artifactId>" + name
            + "</artifactId><version>1</version><dependencies>" + dependencies + "</dependencies></project>";
    }

    @Test
    void build_withServicesInFourLanguages_connectsThem() throws IOException {
        createFiles(Map.ofEntries(
            Map.entry("docker-compose.yml", """
                services:
                  web: {build: ./web, environment: {API_URL: "http://orders:8080"}}
                  orders:
                    build: {context: ., dockerfile: dotnet/Orders.Api/Dockerfile}
                    environment: ["Db=Host=orders-db;Database=orders", "Billing=http://billing:8080"]
                  billing: {build: ./billing, environment: {DB_URL: "jdbc:mysql://billing-db:3306/billing"}}
                  mailer: {build: ./mailer}
                  orders-db: {image: "postgres:17"}
                  billing-db: {image: "mysql:9"}
                  kafka: {image: "apache/kafka:4.0.0"}
                  grafana: {image: "grafana/grafana"}
                """),
            Map.entry("web/package.json", """
                {"name": "web", "scripts": {"dev": "vite"}, "dependencies": {"react-dom": "19"}, "devDependencies": {"vite": "7"}}
                """),
            Map.entry("dotnet/Orders.Api/Orders.Api.csproj", """
                <Project Sdk="Microsoft.NET.Sdk.Web"><ItemGroup>
                <PackageReference Include="Npgsql" Version="9.0.0"/></ItemGroup></Project>
                """),
            Map.entry("dotnet/Orders.Api/Publisher.cs", """
                using Confluent.Kafka;
                public class Publisher {
                    private readonly IProducer<string, string> producer;
                    public async Task Send() { await producer.ProduceAsync("order-created", new Message<string, string>()); }
                }
                """),
            Map.entry("billing/pom.xml", pom("billing", "org.springframework.kafka:spring-kafka", "com.mysql:mysql-connector-j")),
            Map.entry("billing/src/main/java/shop/App.java", SPRING_APP),
            Map.entry("billing/src/main/java/shop/Listener.java", """
                package shop;
                import org.springframework.kafka.annotation.KafkaListener;
                public class Listener {
                    @KafkaListener(topics = "order-created")
                    public void onOrder(OrderCreated event) {}
                }
                """),
            Map.entry("mailer/requirements.txt", "flask\nkafka-python==2.0.2\n"),
            Map.entry("mailer/app.py", "from flask import Flask\napp = Flask(__name__)\n")));

        Deployment deployment = deployment();

        assertThat(containers(deployment)).containsExactly("billing: SERVICE Spring Boot", "billing-db: DATABASE MySQL",
            "kafka: MESSAGE_BROKER Kafka", "mailer: SERVICE Flask", "orders: SERVICE ASP.NET Core",
            "orders-db: DATABASE PostgreSQL", "web: SERVICE React");
        assertThat(connections(deployment)).containsExactly("billing USES billing-db", "billing SUBSCRIBES kafka",
            "mailer USES kafka", "orders CALLS billing", "orders PUBLISHES kafka", "orders USES orders-db", "web CALLS orders");
        assertThat(deployment.containers()).filteredOn(container -> container.metadata().containsKey(Deployment.ENTRY_POINT))
            .extracting(Component::name).containsExactly("web");
        assertThat(deployment.relationships()).filteredOn(relationship -> relationship.targetId().equals("kafka"))
            .extracting(Relationship::description).containsExactly("1 event", null, "1 event");
    }

    @Test
    void build_withoutDeploymentFiles_usesCodeAndConfiguration() throws IOException {
        createFiles(Map.of(
            "orders/pom.xml", pom("orders", "org.postgresql:postgresql", "com.h2database:h2", "com.stripe:stripe-java"),
            "orders/src/main/java/shop/App.java", SPRING_APP,
            "orders/src/main/resources/application.yml", "billing:\n  url: http://localhost:8082\nswagger.url: http://localhost:8083\n",
            "billing/pom.xml", pom("billing", "org.mongodb:mongodb-driver-sync"),
            "billing/src/main/java/shop/App.java", SPRING_APP,
            "billing/src/main/resources/application.yml", "spring:\n  application:\n    name: billing\nserver:\n  port: 8082\n",
            "gateway/pom.xml", pom("gateway", "org.springframework.cloud:spring-cloud-starter-gateway"),
            "gateway/src/main/java/shop/App.java", SPRING_APP,
            "gateway/src/main/resources/application.yml", "server:\n  port: 8083\nroutes:\n  - uri: lb://orders\n"));
        createFile("tool/pom.xml", pom("tool"));
        createFile("tool/src/main/java/shop/Tool.java",
            "package shop; class Tool { public static void main(String[] args) {} }");

        Deployment deployment = deployment();

        assertThat(containers(deployment)).containsExactly("billing: SERVICE Spring Boot", "billing database: DATABASE MongoDB",
            "gateway: API_GATEWAY Spring Boot", "orders: SERVICE Spring Boot", "orders database: DATABASE PostgreSQL",
            "Stripe: EXTERNAL null");
        assertThat(connections(deployment)).containsExactly("billing USES billing-database", "gateway CALLS orders",
            "orders CALLS billing", "orders USES orders-database", "orders USES stripe");
    }

    @Test
    void build_withConfigurationServer_readsTheFileOfEachService() throws IOException {
        createFiles(Map.of(
            "docker-compose.yml", """
                services:
                  account-service: {image: "someone/shop-account"}
                  account-mongodb: {image: "mongo:8"}
                  migrate: {build: ./account}
                  ghost: {}
                """,
            "account/pom.xml", pom("account"),
            "account/src/main/java/shop/App.java", SPRING_APP,
            "config/shared/account-service.yml", "spring:\n  data:\n    mongodb:\n      host: account-mongodb\n"));

        Deployment deployment = deployment();

        assertThat(containers(deployment))
            .containsExactly("account-mongodb: DATABASE MongoDB", "account-service: SERVICE Spring Boot");
        assertThat(connections(deployment)).containsExactly("account-service USES account-mongodb");
    }

    @Test
    void build_withComposeAndKubernetes_mergesDifferentNames() throws IOException {
        createFiles(Map.of(
            "docker-compose.yml", """
                services:
                  orders: {build: ./orders, environment: {DB: "jdbc:postgresql://db:5432/orders"}}
                  web: {image: "shop/web"}
                  db: {image: "postgres:17"}
                """,
            "k8s/orders.yaml", """
                apiVersion: apps/v1
                kind: Deployment
                metadata: {name: orders-api}
                spec: {template: {metadata: {labels: {app: orders}}, spec: {containers: [{image: shop/orders, env: [
                  {name: DB, value: 'jdbc:postgresql://postgres:5432/orders'}]}]}}}
                ---
                apiVersion: v1
                kind: Service
                metadata: {name: orders-svc}
                spec: {type: LoadBalancer, selector: {app: orders}}
                ---
                apiVersion: apps/v1
                kind: Deployment
                metadata: {name: web}
                spec: {template: {spec: {containers: [{image: shop/web, env: [{name: API, value: 'http://orders-svc'}]}]}}}
                ---
                apiVersion: apps/v1
                kind: StatefulSet
                metadata: {name: postgres}
                spec: {template: {metadata: {labels: {app: postgres}}, spec: {containers: [{image: 'postgres:17'}]}}}
                ---
                apiVersion: v1
                kind: Service
                metadata: {name: postgres}
                spec: {selector: {app: postgres}}
                """,
            "orders/pom.xml", pom("orders", "org.postgresql:postgresql"),
            "orders/src/main/java/shop/App.java", SPRING_APP));

        Deployment deployment = deployment();

        assertThat(containers(deployment))
            .containsExactly("db: DATABASE PostgreSQL", "orders: SERVICE Spring Boot", "web: SERVICE web");
        assertThat(connections(deployment)).containsExactly("orders USES db", "web CALLS orders");
        assertThat(deployment.containers()).filteredOn(container -> container.metadata().containsKey(Deployment.ENTRY_POINT))
            .extracting(Component::name).containsExactly("orders");
    }

    /** An application as Laravel 12 creates it, with connections to two databases. */
    private void createLaravelShop() throws IOException {
        createFiles(Map.of(
            "shop/artisan", "<?php define('LARAVEL_START', microtime(true));",
            "shop/composer.json", """
                {"name": "laravel/laravel", "type": "project", "require": {"laravel/framework": "^12.0", "mongodb/laravel-mongodb": "^5.0",
                 "sentry/sentry-laravel": "^4.0"}}""",
            "shop/resources/views/home.blade.php", "<html></html>",
            "shop/config/database.php", """
                <?php return ['default' => env('DB_CONNECTION', 'mysql'), 'connections' => [
                    'mysql' => ['driver' => 'mysql', 'host' => env('DB_HOST')],
                    'history' => ['driver' => 'mongodb', 'dsn' => env('HISTORY_DSN')]]];""",
            "shop/config/horizon.php", "<?php return [];",
            "shop/config/reverb.php", "<?php return [];",
            "shop/config/payments.php", "<?php return ['url' => env('PAYMENTS_URL', 'https://api.acme-pay.com')];",
            "shop/routes/console.php", "<?php Schedule::command('x')->daily();"));
    }

    @Test
    void build_withLaravel_usesItsConfiguration() throws IOException {
        createLaravelShop();

        Deployment deployment = deployment();

        assertThat(containers(deployment)).containsExactly("acme-pay.com: EXTERNAL null", "history: DATABASE MongoDB",
            "Redis: CACHE Redis", "Sentry: EXTERNAL null", "shop: SERVICE Laravel", "shop database: DATABASE MySQL",
            "shop queue workers: SERVICE Laravel Horizon", "shop scheduler: SERVICE Laravel",
            "shop websocket server: SERVICE Laravel Reverb");
        assertThat(connections(deployment)).containsExactlyInAnyOrder("shop USES acme-pay-com", "shop USES history",
            "shop USES redis", "shop USES sentry", "shop USES shop-database", "shop CALLS shop-websocket-server",
            "shop-queue-workers USES redis", "shop-queue-workers USES shop-database",
            "shop-scheduler USES redis", "shop-scheduler USES shop-database");
        assertThat(deployment.containers()).filteredOn(container -> container.metadata().containsKey(Deployment.ENTRY_POINT))
            .extracting(Component::name).containsExactly("shop");
    }

    @Test
    void build_withLaravelAndCompose_usesDeclaredContainers() throws IOException {
        createLaravelShop();
        createFiles(Map.of(
            "docker-compose.yml", """
                services:
                  app: {build: ./shop}
                  worker: {build: ./shop, command: php artisan horizon}
                  db: {image: "mysql:9"}
                  history: {image: "mongo:8"}
                  cache: {image: "redis:8"}
                  billing: {build: ./billing, environment: {SHOP: "http://app:80"}}
                """,
            "billing/pom.xml", pom("billing", "com.mysql:mysql-connector-j"),
            "billing/src/main/java/shop/App.java", SPRING_APP));

        Deployment deployment = deployment();

        assertThat(deployment.containers()).extracting(Component::name).containsExactlyInAnyOrder("app", "worker", "db", "history",
            "cache", "billing", "acme-pay.com", "Sentry");
        assertThat(connections(deployment)).contains("billing CALLS app", "billing USES db", "app USES db", "app USES history",
            "app USES cache", "worker USES db", "worker USES cache");
    }

    @Test
    void build_withComposeVariables_resolvesThem() throws IOException {
        createFile(".env", "CART_HOST=cart\nCART_ADDR=${CART_HOST}:${CART_PORT}\nCART_PORT=7070\nSTORE_IMAGE=valkey/valkey:8\n");
        createFile("settings/cart.env", "STORE=redis://store:6379");
        createFile("proxy/nginx.conf", "# proxy_pass http://store;\nproxy_pass http://web:80;");
        createFile("docker-compose.yml", """
            x-defaults: &defaults
              image: example/shop-jobs:1
              environment: {STORE_HOST: store}
            services:
              web:
                image: example/web:1
                environment: [CART_ADDR, UNKNOWN]
              cart: {image: example/cart:1, env_file: settings/cart.env}
              store: {image: "${STORE_IMAGE}"}
              proxy: {image: "nginx:${NGINX:-1.27}", volumes: ["./proxy/nginx.conf:/etc/nginx/nginx.conf:ro"]}
              jobs: *defaults
              jobs-mail: {<<: *defaults, command: mail}
              jobs-index: {<<: *defaults, command: index}
            """);

        Deployment deployment = deployment();

        assertThat(containers(deployment)).containsExactlyInAnyOrder("web: SERVICE web", "cart: SERVICE cart", "store: CACHE Redis",
            "proxy: API_GATEWAY nginx", "jobs: SERVICE shop-jobs");
        assertThat(connections(deployment)).containsExactlyInAnyOrder("web CALLS cart", "cart USES store", "proxy CALLS web",
            "jobs USES store");
        assertThat(deployment.containers()).filteredOn(container -> container.name().equals("jobs")).first()
            .extracting(Component::description).isEqualTo("3 containers with the same image: jobs, jobs-index, jobs-mail");
    }

    @Test
    void build_withSeveralRepositories_findsHostsInCode() throws IOException {
        createFile("deploy/docker-compose.yml", """
            services:
              web: {image: example/web:1}
              orders: {image: example/orders:1}
              orders-db: {image: example/orders-db:1}
            """);
        createFile("web/.git/HEAD", "");
        createFile("web/package.json", "{\"name\": \"web\", \"scripts\": {\"start\": \"x\"}, \"dependencies\": {\"express\": \"4\"}}");
        createFile("web/api/endpoints.js", "// http://orders-db\nconst url = util.format('http://orders%s/list', domain);");
        createFile("orders/.git/HEAD", "");
        createFile("orders/cmd/app/main.go",
            "package main\nfunc main() {\n  dsn := \"user:pw@tcp(orders-db:3306)/x\"\n  http.ListenAndServe(dsn, nil)\n}");

        Deployment deployment = deployment(Map.of(tempDir.resolve("web"), "web", tempDir.resolve("orders"), "orders"));

        assertThat(connections(deployment)).containsExactlyInAnyOrder("web CALLS orders", "orders USES orders-db");
        assertThat(deployment.containers()).extracting(container -> container.metadata().get(Deployment.REPOSITORY))
            .containsExactly("orders", null, "web");
    }

    @Test
    void build_withOnlyALibrary_returnsOneContainer() throws IOException {
        createFiles(Map.of("pom.xml", pom("library"), "src/main/java/shop/Util.java", "package shop; public class Util {}"));

        assertThat(deployment().containers()).singleElement().satisfies(container -> {
            assertThat(container.name()).isEqualTo("Shop");
            assertThat(container.repository()).isEqualTo(".");
        });
    }

    @Test
    void build_withEmptyProject_returnsNothing() {
        assertThat(deployment().isEmpty()).isTrue();
    }

    @Test
    void build_withAddressesInImagesAndDefaults_findsTheLinks() throws IOException {
        createFile("docker-compose.yaml", """
            services:
              web: {build: web, image: shop/web}
              cart: {build: {context: cart}, image: shop/cart}
              ratings: {build: ratings, image: shop/ratings}
              user: {image: shop/user}
              catalogue: {image: shop/catalogue}
            """);
        createFile("web/Dockerfile", """
            FROM nginx:1
            # ENV OLD_HOST=ratings
            ENV CART_HOST=cart \\
                USER_HOST=user
            """);
        createFile("cart/Dockerfile", "FROM node:22\n");
        createFile("cart/package.json", "{\"name\": \"cart\", \"main\": \"server.js\", \"dependencies\": {\"express\": \"4\"}}");
        createFile("cart/server.js", "const host = process.env.CATALOGUE_HOST || 'catalogue';\nconst level = process.env.LEVEL || 'user';\n");
        createFile("ratings/Dockerfile", "FROM php:8\n");
        createFile("ratings/html/composer.json", "{}");
        createFile("ratings/html/src/Kernel.php", "<?php\n$url = getenv('CATALOGUE_URL') ?: 'http://catalogue:8080';\n");

        Deployment deployment = deployment();

        assertThat(connections(deployment)).containsExactlyInAnyOrder(
            "web CALLS cart", "web CALLS user", "cart CALLS catalogue", "ratings CALLS catalogue");
        assertThat(containers(deployment)).contains("cart: SERVICE Express");
    }

    @Test
    void build_withWebhooksAndAddresses_showsOtherSystemsAndWhereTheyAre() throws IOException {
        createFiles(Map.of(
            "pom.xml", pom("pay", "org.springframework.boot:spring-boot-starter-web", "com.stripe:stripe-java"),
            "src/main/java/shop/App.java", SPRING_APP,
            "src/main/java/shop/Hooks.java", """
                package shop;
                import org.springframework.web.bind.annotation.*;
                @RestController
                public class Hooks {
                    // https://api.ignored.com/v1
                    private static final String BOT = "https://api.telegram.org/bot";
                    private static final String DOCS = "https://docs.github.com/en/rest";
                    private static final String OWN = "https://api.shop.com/v1";
                    @PostMapping("/webhooks/whatsapp")
                    public void whatsapp() {}
                    @PostMapping("/webhooks/deliveries")
                    public void deliveries() {}
                    @GetMapping("/google/callback")
                    public void google() {}
                    @PostMapping("/api/accounts/webhooks")
                    public void manage() {}
                }
                """,
            "src/main/java/shop/Webhook.java", """
                package shop;
                @Entity
                @Table(name = "webhooks")
                public class Webhook { @Id private Long id; private String url; }
                """,
            "src/main/resources/application.properties", "crm=https://api.hubapi.com/crm/v3\n"));

        Deployment deployment = deployment();

        assertThat(deployment.traces()).filteredOn(trace -> trace.kind() != Trace.Kind.LIBRARY)
            .extracting(trace -> trace.sourceId() + " " + trace.kind() + " " + trace.targetId() + " " + trace.text())
            .containsExactlyInAnyOrder(
                "pay CODE telegram https://api.telegram.org/bot", "pay SETTING hubspot https://api.hubapi.com/crm/v3",
                "whatsapp WEBHOOK_IN pay POST /webhooks/whatsapp", "systems-that-send-webhooks WEBHOOK_IN pay POST /webhooks/deliveries",
                "google SIGN_IN pay GET /google/callback", "pay WEBHOOK_OUT systems-that-receive-webhooks webhooks.url");
        assertThat(deployment.traces()).filteredOn(trace -> trace.kind() == Trace.Kind.CODE).singleElement()
            .satisfies(trace -> assertThat(trace.file() + ":" + trace.line()).isEqualTo("src/main/java/shop/Hooks.java:6"));
        assertThat(deployment.traces()).filteredOn(trace -> trace.kind() == Trace.Kind.LIBRARY)
            .extracting(Trace::targetId, Trace::text).contains(org.assertj.core.groups.Tuple.tuple("stripe", "com.stripe:stripe-java 1"));
        assertThat(connections(deployment)).contains("whatsapp CALLS pay", "pay CALLS telegram", "pay USES stripe");
    }
}
