package com.docarchitect;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs the commands end to end on a small project.
 */
class DocArchitectCLITest {

    private static final String CONTROLLER = """
        package shop;
        import org.springframework.web.bind.annotation.*;
        @RestController
        @RequestMapping("/orders")
        public class OrderController {
            @GetMapping("/{id}")
            public Order get(@PathVariable Long id) { return null; }
            @PostMapping
            public Order create(@RequestBody Order order) { return null; }
        }
        """;

    @TempDir
    private Path project;

    private final PrintStream originalOut = System.out;
    private final PrintStream originalErr = System.err;
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    @BeforeEach
    void setUp() throws IOException {
        System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
        write("pom.xml", """
            <project>
              <groupId>shop</groupId><artifactId>order-service</artifactId><version>1.0</version>
              <dependencies><dependency>
                <groupId>org.springframework</groupId><artifactId>spring-web</artifactId><version>6.0</version>
              </dependency></dependencies>
            </project>
            """);
        write("src/main/java/shop/OrderController.java", CONTROLLER);
        write("src/test/java/shop/FakeController.java", CONTROLLER.replace("OrderController", "FakeController")
            .replace("/orders", "/fake"));
    }

    @AfterEach
    void restoreStreams() {
        System.setOut(originalOut);
        System.setErr(originalErr);
    }

    private void write(String path, String content) throws IOException {
        Path file = project.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private String output(String path) throws IOException {
        return Files.readString(project.resolve("docs/architecture").resolve(path));
    }

    @Test
    void initThenValidateThenScan_documentsProject() throws IOException {
        String directory = project.toString();
        assertThat(DocArchitectCLI.execute("init", directory)).isZero();
        assertThat(DocArchitectCLI.execute("init", directory)).isEqualTo(1);
        assertThat(DocArchitectCLI.execute("validate", project.resolve("docarchitect.yaml").toString())).isZero();
        assertThat(DocArchitectCLI.execute("scan", directory)).isZero();

        assertThat(output("api/api-catalog.md")).contains("/orders/{id}").doesNotContain("/fake");
        assertThat(output("dependencies/dependency-matrix.md")).contains("## order-service", "spring-web");
        assertThat(output("index.md")).contains("# " + project.getFileName(), "| Dependencies | 1 |")
            .doesNotContain("files skipped** (-");

        Matcher links = Pattern.compile("]\\(([^)]+)\\)").matcher(output("index.md"));
        int count = 0;
        while (links.find()) {
            assertThat(project.resolve("docs/architecture").resolve(links.group(1))).exists();
            count++;
        }
        assertThat(count).isGreaterThan(10);
    }

    @Test
    void scan_usesConfiguration() throws IOException {
        write("docarchitect.yaml", """
            project: {name: "My Shop", version: "3.1"}
            repositories: [{name: orders, path: "."}]
            scanners: {includeTestCode: true}
            generators: {enabled: [sokrates]}
            output:
              directory: build/arch
              generateIndex: false
              layout: flat
              json: {enabled: false}
              openapi: {enabled: true, path: api.json}
            """);

        assertThat(DocArchitectCLI.execute("scan", project.toString())).isZero();

        Path directory = project.resolve("build/arch");
        try (var files = Files.list(directory)) {
            assertThat(files.map(file -> file.getFileName().toString()))
                .containsExactlyInAnyOrder("sokrates-scope.json", "api.json");
        }
        JsonNode api = new ObjectMapper().readTree(directory.resolve("api.json").toFile());
        assertThat(api.at("/info/title").asText()).isEqualTo("My Shop");
        assertThat(api.at("/info/version").asText()).isEqualTo("3.1");
        assertThat(api.path("paths").has("/fake")).isTrue();
    }

    @Test
    void scanAndGenerate_useSettingsOfGeneratorsAndExportSchemas() throws IOException {
        write("src/main/java/shop/HookController.java", """
            package shop;
            import org.springframework.web.bind.annotation.*;
            @RestController
            class HookController {
                @PostMapping("/webhooks/pay")
                public Receipt pay(@RequestBody Payment payment) { return null; }
            }
            """);
        write("src/main/java/shop/Payment.java", "package shop; record Payment(int amount) {}");
        write("src/main/java/shop/Receipt.java", "package shop; record Receipt(String number) {}");
        write("docarchitect.yaml", """
            generators: {mermaid: {externalNodes: {nameFromPath: false, defaultName: Bank}}}
            output: {openapi: {enabled: true, title: Payments}}
            """);
        String config = project.resolve("docarchitect.yaml").toString();

        assertThat(DocArchitectCLI.execute("validate", config)).isZero();
        assertThat(DocArchitectCLI.execute("scan", project.toString())).isZero();

        assertThat(output("api/openapi.yaml")).contains("Payments", "#/components/schemas/Payment", "#/components/schemas/Receipt");
        assertThat(output("messaging/message-flow.md")).contains("external_Bank", "POST /webhooks/pay");
        Matcher link = Pattern.compile("]\\(\\.\\./(api/api-catalog\\.md)#([^)]+)\\)").matcher(output("messaging/message-catalog.md"));
        assertThat(link.find()).isTrue();
        assertThat(output(link.group(1))).contains("<a id=\"" + link.group(2) + "\"></a>");

        Path generated = project.resolve("generated");
        assertThat(DocArchitectCLI.execute("generate", "-t", "message-flow", "-c", config,
            "-i", project.resolve("docs/architecture/model.json").toString(), "-o", generated.toString())).isZero();
        assertThat(Files.readString(generated.resolve("messaging/message-flow.md"))).contains("external_Bank");
        assertThat(Files.readString(generated.resolve("messaging/message-catalog.md"))).contains("POST /webhooks/pay")
            .doesNotContain("api-catalog.md");
    }

    @Test
    void scan_twice_writesIdenticalModel() throws IOException {
        DocArchitectCLI.execute("scan", project.toString());
        String first = output("model.json");
        DocArchitectCLI.execute("scan", project.toString());

        assertThat(output("model.json")).isEqualTo(first).doesNotContain(project.toString());
    }

    @Test
    void scan_withInvalidInput_fails() throws IOException {
        assertThat(DocArchitectCLI.execute("scan", project.resolve("missing").toString())).isEqualTo(1);
        assertThat(DocArchitectCLI.execute("scan", project.toString(), "-c", "missing.yaml")).isEqualTo(1);
        write("docarchitect.yaml", "generators: {enabled: [plantuml]}");
        assertThat(DocArchitectCLI.execute("scan", project.toString())).isEqualTo(1);
        assertThat(DocArchitectCLI.execute("validate", project.resolve("docarchitect.yaml").toString())).isEqualTo(1);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("plantuml");
    }

    @Test
    void scan_withDryRun_writesNothing() {
        assertThat(DocArchitectCLI.execute("scan", project.toString(), "--dry-run")).isZero();
        assertThat(project.resolve("docs")).doesNotExist();
    }

    @Test
    void quiet_suppressesOutputOfSubcommands() {
        assertThat(DocArchitectCLI.execute("-q", "scan", project.toString())).isZero();
        assertThat(out.size()).isZero();
        assertThat(project.resolve("docs/architecture/index.md")).exists();
    }

    @Test
    void diff_reportsBreakingChanges() throws IOException {
        DocArchitectCLI.execute("scan", project.toString());
        Path baseline = Files.copy(project.resolve("docs/architecture/model.json"), project.resolve("baseline.json"));
        List<String> arguments = List.of("diff", project.toString(), "-b", baseline.toString(), "--fail-on-breaking-changes");
        assertThat(DocArchitectCLI.execute(arguments.toArray(String[]::new))).isZero();

        write("src/main/java/shop/OrderController.java", CONTROLLER.replace("/{id}", "/by-id/{id}"));
        Path report = project.resolve("out/changes.md");

        assertThat(DocArchitectCLI.execute("diff", project.toString(), "-b", baseline.toString(), "-o", report.toString())).isZero();
        assertThat(Files.readString(report)).contains("1 breaking", "GET /orders/{id} (OrderController)");
        assertThat(DocArchitectCLI.execute(arguments.toArray(String[]::new))).isEqualTo(1);
        assertThat(DocArchitectCLI.execute("diff", project.toString(), "-b", "missing.json")).isEqualTo(2);
        assertThat(DocArchitectCLI.execute("diff", "-b", baseline.toString(), "--current", baseline.toString())).isZero();
    }

    @Test
    void diff_failsOnChosenSeverityAndOnIncompleteScan() throws IOException {
        String module = """
            <project>
              <parent><groupId>shop</groupId><artifactId>parent</artifactId><version>1.0</version></parent>
              <artifactId>%s</artifactId><dependencies>%s</dependencies>
            </project>
            """;
        write("core/pom.xml", module.formatted("core", ""));
        DocArchitectCLI.execute("scan", project.toString());
        String baseline = Files.copy(project.resolve("docs/architecture/model.json"), project.resolve("baseline.json")).toString();
        write("core/pom.xml", module.formatted("core",
            "<dependency><groupId>shop</groupId><artifactId>order-service</artifactId></dependency>"));

        assertThat(DocArchitectCLI.execute("diff", project.toString(), "-b", baseline, "--fail-on", "breaking")).isZero();
        assertThat(DocArchitectCLI.execute("diff", project.toString(), "-b", baseline, "--fail-on", "significant")).isEqualTo(1);
        assertThat(out.toString(StandardCharsets.UTF_8)).contains("| added | Internal dependency | core → order-service |");

        write("core/pom.xml", "<project><broken");
        assertThat(DocArchitectCLI.execute("diff", project.toString(), "-b", baseline)).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("the scan is incomplete", "maven-dependencies");
    }

    @Test
    void generate_createsRequestedDiagramFromSavedModel() {
        DocArchitectCLI.execute("scan", project.toString());
        String model = project.resolve("docs/architecture/model.json").toString();
        Path target = project.resolve("generated");

        assertThat(DocArchitectCLI.execute("generate", "-t", "dependency-graph", "-g", "mermaid", "-i", model,
            "-o", target.toString())).isZero();

        assertThat(target.resolve("dependencies/dependency-graph.md")).content().contains("spring-web");
        assertThat(target.resolve("api")).doesNotExist();
        assertThat(DocArchitectCLI.execute("generate", "-t", "all", "-i", model, "-o", target.toString())).isZero();
        assertThat(target.resolve("api/api-catalog.md")).exists();
        assertThat(DocArchitectCLI.execute("generate", "-t", "unknown", "-i", model)).isEqualTo(1);
        assertThat(DocArchitectCLI.execute("generate", "-t", "all", "-i", "missing.json")).isEqualTo(1);
    }

    @Test
    void help_andList_succeed() {
        assertThat(DocArchitectCLI.execute()).isZero();
        assertThat(DocArchitectCLI.execute("list", "scanners")).isZero();
        assertThat(out.toString(StandardCharsets.UTF_8)).contains("maven-dependencies");
    }

    @Test
    void scan_withSeveralRepositories_connectsTheirEvents() throws IOException {
        String build = """
            <project><groupId>shop</groupId><artifactId>%s</artifactId><version>1</version><dependencies><dependency>
            <groupId>org.springframework.kafka</groupId><artifactId>spring-kafka</artifactId><version>4.0</version>
            </dependency></dependencies></project>
            """;
        write("orders/pom.xml", build.formatted("orders"));
        write("orders/src/main/java/orders/Checkout.java", """
            package orders;
            class Checkout {
                private KafkaTemplate<String, Paid> template;
                void pay(Paid paid) { template.send("paid", paid); }
            }
            """);
        write("orders/src/main/java/orders/Paid.java", "package orders; record Paid(int orderId, String note) {}");
        write("mail/pom.xml", build.formatted("mail"));
        write("mail/src/main/java/mail/Mailer.java", """
            package mail;
            class Mailer {
                @KafkaListener(topics = "paid") void on(Paid paid) {}
                @KafkaListener(topics = "payd") void typo(Paid paid) {}
            }
            """);
        write("docarchitect.yaml", """
            repositories: [{name: orders, path: orders}, {name: mail, path: mail}]
            output: {asyncapi: {enabled: true}}
            """);

        assertThat(DocArchitectCLI.execute("validate", project.resolve("docarchitect.yaml").toString())).isZero();
        assertThat(DocArchitectCLI.execute("scan", project.toString())).isZero();

        assertThat(output("messaging/message-catalog.md")).contains("| paid | kafka | Paid | orders (Checkout) | mail (Mailer) |",
            "### No Sender Found", "| payd |");
        assertThat(output("messaging/message-flow.md")).contains("## Events Between Services");
        JsonNode api = new com.fasterxml.jackson.dataformat.yaml.YAMLMapper().readTree(output("asyncapi/orders.yaml"));
        assertThat(api.at("/operations/send-paid/action").asText()).isEqualTo("send");
        assertThat(api.at("/channels/paid/address").asText()).isEqualTo("paid");
        assertThat(api.at("/components/schemas/Paid/properties/orderId/type").asText()).isEqualTo("integer");
        assertThat(output("asyncapi/mail.yaml")).contains("receive-paid", "receive-payd").doesNotContain("send-");
        assertThat(output("model.json")).contains("\"service\" : \"orders\"", "orders/src/main/java/orders/Checkout.java");
    }
}
