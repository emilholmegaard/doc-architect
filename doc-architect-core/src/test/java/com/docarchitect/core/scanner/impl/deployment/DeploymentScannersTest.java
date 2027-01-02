package com.docarchitect.core.scanner.impl.deployment;

import com.docarchitect.core.model.Component;
import com.docarchitect.core.model.ComponentType;
import com.docarchitect.core.scanner.DeploymentFacts;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScannerTestBase;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * Tests the scanners that read deployment files.
 */
class DeploymentScannersTest extends ScannerTestBase {

    private static List<String> relationships(DeploymentFacts facts) {
        return facts.relationships().stream().map(relationship -> relationship.sourceId() + " " + relationship.type() + " "
            + relationship.targetId() + (relationship.technology() == null ? "" : " " + relationship.technology())).toList();
    }

    @Test
    void docker_readsServicesPortsAndLinks() throws IOException {
        createFiles(Map.of(
            "docker-compose.yml", """
                services:
                  api:
                    build: {context: ., dockerfile: src/Api/Dockerfile}
                    ports: ["127.0.0.1:5000:80", "9000"]
                    environment: {DB: "server=db;user=sa", AUTH: "http://auth:80", CORS_ORIGINS: "http://proxy:80"}
                    depends_on: {db: {condition: service_healthy}}
                    labels: ["traefik.enable=true"]
                  auth: {build: "https://github.com/example/auth.git", depends_on: [db]}
                  db: {image: "postgres:17"}
                  proxy: {image: "traefik:v3", ports: [{published: 80, target: 80}]}
                """,
            "src/Api/Dockerfile", "FROM scratch",
            "e2e-tests/docker-compose.yml", "services: {browser: {image: selenium}}",
            "broken/compose.yml", "services: [",
            ".github/workflows/docker-compose.yml", "services: {ci: {image: x}}"));

        ScanResult result = new DockerScanner().scan(context);

        assertThat(result.deployment().containers())
            .extracting(Component::name, Component::technology, Component::repository,
                container -> container.metadata().get(DeploymentFacts.PORTS))
            .containsExactly(tuple("api", null, "src/Api", "5000"), tuple("auth", null, null, null),
                tuple("db", "postgres:17", null, null), tuple("proxy", "traefik:v3", null, "80"));
        assertThat(relationships(result.deployment())).containsExactlyInAnyOrder("api CALLS auth HTTP", "api CALLS db",
            "api DEPENDS_ON db", "proxy CALLS api HTTP", "auth DEPENDS_ON db");
        assertThat(result.deployment().evidence()).extracting(DeploymentFacts.Evidence::file)
            .containsExactly("src/Api/Dockerfile");
        assertThat(result.warnings()).containsExactly("broken/compose.yml isn't a valid YAML file");
    }

    @Test
    void aspire_readsResourcesAndReferences() throws IOException {
        createFiles(Map.of(
            "Shop.AppHost/Program.cs", """
                var builder = DistributedApplication.CreateBuilder(args);
                // var old = builder.AddRedis("old");
                var redis = builder.AddRedis("cache");
                var db = builder.AddPostgres("postgres").AddDatabase("ordersdb");
                var orders = builder.AddProject<Projects.Orders_Api>("orders-api")
                    .WithReference(db).WithReference(redis)
                    .WithEnvironment(context => { context.Add("a", 1); });
                var ordersUrl = orders.GetEndpoint("http");
                var web = builder.AddNpmApp("web", "../web").WithEnvironment("API", ordersUrl);
                orders.WithEnvironment("WEB_CLIENT", web.GetEndpoint("http"));
                builder.AddYarp("gateway").WithConfiguration(yarp => { yarp.AddRoute(orders); });
                builder.AddExternalService("payments", "https://payments.example.com");
                builder.AddContainer("search", "elasticsearch:9");
                builder.AddParameter("secret");
                builder.Build().Run();
                """,
            "Orders.Api/Orders.Api.csproj", "<Project/>",
            "web/package.json", "{}",
            "Other.Host/Program.cs", "class Program {}"));
        DotNetAspireScanner scanner = new DotNetAspireScanner();

        assertThat(scanner.appliesTo(context)).isTrue();
        DeploymentFacts facts = scanner.scan(context).deployment();

        assertThat(facts.containers()).extracting(Component::name, Component::type, Component::technology, Component::repository)
            .containsExactlyInAnyOrder(
                tuple("cache", ComponentType.CACHE, "Redis", null),
                tuple("ordersdb", ComponentType.DATABASE, "PostgreSQL", null),
                tuple("orders-api", ComponentType.UNKNOWN, null, "Orders.Api"),
                tuple("web", ComponentType.UNKNOWN, null, "web"),
                tuple("gateway", ComponentType.API_GATEWAY, "YARP", null),
                tuple("payments", ComponentType.EXTERNAL, null, null),
                tuple("search", ComponentType.UNKNOWN, "elasticsearch:9", null));
        assertThat(relationships(facts)).containsExactlyInAnyOrder("orders-api CALLS ordersdb", "orders-api CALLS cache",
            "web CALLS orders-api", "gateway CALLS orders-api");
    }

    @Test
    void aspire_withoutHost_doesNotApply() throws IOException {
        createFile("Program.cs", "class Program {}");

        assertThat(new DotNetAspireScanner().appliesTo(context)).isFalse();
    }
}
