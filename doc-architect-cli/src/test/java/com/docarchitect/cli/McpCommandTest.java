package com.docarchitect.cli;

import com.docarchitect.DocArchitectCLI;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Compares with Git commits, and talks to the MCP server like an assistant does.
 */
@Timeout(60)
class McpCommandTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    private Path directory;

    private final InputStream originalIn = System.in;
    private final PrintStream originalOut = System.out;
    private final PrintStream originalErr = System.err;
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();
    private Path repository;
    private Path project;
    private int id;

    @BeforeEach
    void setUp() throws Exception {
        System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
        System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
        repository = Files.createDirectory(directory.resolve("shop"));
        project = repository.resolve("orders");
        try (Git git = Git.init().setInitialBranch("main").setDirectory(repository.toFile()).call()) {
            writePom("spring-web");
            Files.writeString(repository.resolve("pom.xml"), "<project><artifactId>outside</artifactId></project>");
            Files.createSymbolicLink(project.resolve("link"), Path.of("/etc"));
            commit(git);
            git.checkout().setCreateBranch(true).setName("feature").call();
            writePom("spring-web", "kafka-clients");
            commit(git);
        }
        // Not committed
        writePom("spring-web", "kafka-clients", "jackson-core");
    }

    @AfterEach
    void restoreStreams() {
        System.setIn(originalIn);
        System.setOut(originalOut);
        System.setErr(originalErr);
    }

    private void writePom(String... dependencies) throws IOException {
        StringBuilder pom = new StringBuilder("<project><groupId>shop</groupId><artifactId>orders</artifactId>")
            .append("<version>1.0</version><dependencies>");
        for (String dependency : dependencies) {
            pom.append("<dependency><groupId>org.example</groupId><artifactId>").append(dependency)
                .append("</artifactId><version>1.0</version></dependency>");
        }
        Files.createDirectories(project);
        Files.writeString(project.resolve("pom.xml"), pom.append("</dependencies></project>"));
    }

    private static void commit(Git git) throws Exception {
        git.add().addFilepattern(".").call();
        git.commit().setAuthor("Test", "test@example.com").setCommitter("Test", "test@example.com")
            .setSign(false).setMessage("Change").call();
    }

    private static int run(Object command, Object... arguments) {
        String[] texts = java.util.Arrays.stream(arguments).map(Object::toString).toArray(String[]::new);
        return new CommandLine(command).setCaseInsensitiveEnumValuesAllowed(true).execute(texts);
    }

    @Test
    void diff_comparesWithTheCommitWhereTheBranchStarted() throws IOException {
        Path cache = directory.resolve("cache");

        assertThat(run(new DiffCommand(), project, "--base", "auto", "--cache", cache, "--fail-on", "significant")).isEqualTo(1);
        assertThat(out.toString(StandardCharsets.UTF_8)).contains("kafka-clients", "jackson-core")
            .doesNotContain("spring-web", "outside", "removed");
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("Comparing with commit", "of main");
        try (var files = Files.list(cache)) {
            assertThat(files.toList()).singleElement().asString().endsWith(".json");
        }

        out.reset();
        assertThat(run(new DiffCommand(), project, "--base", "HEAD", "--cache", cache)).isZero();
        assertThat(out.toString(StandardCharsets.UTF_8)).contains("jackson-core").doesNotContain("kafka-clients");

        out.reset();
        assertThat(run(new DiffCommand(), project, "--base", "main", "--cache", cache)).isZero();
        assertThat(out.toString(StandardCharsets.UTF_8)).contains("kafka-clients");
    }

    @Test
    void diff_withoutUsableBase_fails() throws IOException {
        assertThat(run(new DiffCommand(), project, "--base", "missing")).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("Git ref not found: missing");

        Path plain = Files.createDirectory(directory.resolve("plain"));
        assertThat(run(new DiffCommand(), plain, "--base", "auto")).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("Not in a Git repository");

        Files.writeString(plain.resolve(".git"), "gitdir: /not/mounted/.git/worktrees/plain");
        assertThat(run(new DiffCommand(), plain, "--base", "auto")).isEqualTo(2);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("mount the main repository");

        assertThat(run(new DiffCommand(), project)).isEqualTo(2);
        assertThat(run(new DiffCommand(), project, "--base", "main", "--baseline", "model.json")).isEqualTo(2);
    }

    @Test
    void server_answersQuestionsUntilTheInputCloses() throws Exception {
        try (PipedOutputStream input = new PipedOutputStream(); PipedInputStream output = new PipedInputStream(1 << 20)) {
            System.setIn(new PipedInputStream(input, 1 << 20));
            System.setOut(new PrintStream(new PipedOutputStream(output), true, StandardCharsets.UTF_8));
            CompletableFuture<Integer> server = CompletableFuture.supplyAsync(() -> run(new McpCommand(), project));
            BufferedReader answers = new BufferedReader(new InputStreamReader(output, StandardCharsets.UTF_8));

            JsonNode start = ask(input, answers, "initialize", Map.of("protocolVersion", "2025-06-18",
                "capabilities", Map.of(), "clientInfo", Map.of("name", "test", "version", "1")));
            assertThat(start.at("/result/serverInfo/name").asText()).isEqualTo("doc-architect");
            assertThat(start.at("/result/instructions").asText()).contains("check_changes");
            send(input, Map.of("jsonrpc", "2.0", "method", "notifications/initialized"));

            JsonNode tools = ask(input, answers, "tools/list", Map.of()).at("/result/tools");
            assertThat(tools.findValuesAsText("name")).contains("architecture_overview", "find_dependencies",
                "list_endpoints", "list_entities", "list_message_flows", "check_changes").doesNotContain("search_findings");
            assertThat(tools).allSatisfy(tool -> assertThat(tool.at("/annotations/readOnlyHint").asBoolean()).isTrue());

            assertThat(call(input, answers, "architecture_overview", Map.of())).contains("# orders", "jackson-core");
            assertThat(call(input, answers, "find_dependencies", Map.of("name", "kafka"))).contains("orders uses");
            assertThat(call(input, answers, "list_endpoints", Map.of("limit", 5))).contains("No API endpoints found");
            assertThat(call(input, answers, "list_entities", Map.of())).contains("No data entities found");
            assertThat(call(input, answers, "list_message_flows", Map.of())).contains("No message flows found");
            assertThat(call(input, answers, "check_changes", Map.of())).contains("of main", "kafka-clients");

            // Scans again after a change
            writePom("spring-web", "a-new-library");
            assertThat(call(input, answers, "check_changes", Map.of("base", "HEAD")))
                .contains("a-new-library", "removed").contains("kafka-clients");

            JsonNode failure = ask(input, answers, "tools/call",
                Map.of("name", "check_changes", "arguments", Map.of("base", "missing")));
            assertThat(failure.at("/result/isError").asBoolean()).isTrue();
            assertThat(failure.at("/result/content/0/text").asText()).isEqualTo("Git ref not found: missing");

            input.close();
            assertThat(server.get(20, TimeUnit.SECONDS)).isZero();
        }
    }

    @Test
    void server_withFindingsInTheConfiguration_answersForOtherTools() throws Exception {
        Path findings = Files.createDirectories(project.resolve("analysis"));
        Files.writeString(project.resolve("docarchitect.yaml"), "findings:\n  directory: analysis\n");
        Files.writeString(findings.resolve("trivy.json"), """
            {"scanner": "trivy", "analyzed_at": "2027-01-02", "summary": "2 packages.", "findings": [
              {"id": "trivy/packages/a", "group": "packages", "title": "a 1.0", "description": "Old.", "severity": "low",
               "confidence": "certain", "evidence": []},
              {"id": "trivy/packages/b", "group": "packages", "title": "b 2.0", "description": "Unsafe.",
               "severity": "critical", "confidence": "likely", "recommendation": "Update to 3.0.",
               "evidence": [{"file": "pom.xml", "start_line": 7, "end_line": 7, "snippet": "b"}]}]}""");
        Files.writeString(findings.resolve("other.json"), "{\"something\": 1}");

        try (PipedOutputStream input = new PipedOutputStream(); PipedInputStream output = new PipedInputStream(1 << 20)) {
            System.setIn(new PipedInputStream(input, 1 << 20));
            System.setOut(new PrintStream(new PipedOutputStream(output), true, StandardCharsets.UTF_8));
            CompletableFuture<Integer> server = CompletableFuture.supplyAsync(() -> run(new McpCommand(), project));
            BufferedReader answers = new BufferedReader(new InputStreamReader(output, StandardCharsets.UTF_8));
            JsonNode start = ask(input, answers, "initialize", Map.of("protocolVersion", "2025-06-18",
                "capabilities", Map.of(), "clientInfo", Map.of("name", "test", "version", "1")));
            assertThat(start.at("/result/instructions").asText()).contains("findings_overview");
            send(input, Map.of("jsonrpc", "2.0", "method", "notifications/initialized"));

            assertThat(call(input, answers, "findings_overview", Map.of()))
                .contains("## trivy", "2 packages.", "- packages: 1 critical, 1 low");
            assertThat(call(input, answers, "search_findings", Map.of())).contains("Showing 2 of 2")
                .containsSubsequence("b 2.0** (critical, likely)", "Suggestion: Update to 3.0.", "`pom.xml:7`", "a 1.0** (low)");
            assertThat(call(input, answers, "search_findings", Map.of("severity", "high", "tool", "trivy")))
                .contains("b 2.0").doesNotContain("a 1.0");
            assertThat(call(input, answers, "search_findings", Map.of("filter", "nothing"))).contains("No findings match");

            input.close();
            assertThat(server.get(20, TimeUnit.SECONDS)).isZero();
        }
    }

    @Test
    void server_withSavedSystems_answersWithoutTheirCode() throws Exception {
        Path systems = Files.createDirectory(directory.resolve("output"));
        for (String name : java.util.List.of("shop", "bank")) {
            Path result = Files.createDirectories(systems.resolve(name).resolve("doc-architect"));
            String library = name.equals("shop") ? "stripe-java" : "paypal-core";
            Files.writeString(result.resolve("model.json"), """
                {"projectName": "%1$s", "components": [{"id": "a", "name": "%1$s-api", "type": "SERVICE"}],
                 "dependencies": [{"sourceComponentId": "a", "groupId": "com.pay", "artifactId": "%2$s", "version": "1.2", "scope": "compile", "direct": true}],
                 "libraryUses": [{"library": "com.pay:%2$s", "version": "1.2", "componentId": "a", "declaredIn": "pom.xml", "line": 7, "files": 1, "examples": ["A.java:3"]}],
                 "deployment": {"containers": [{"id": "api", "name": "api", "type": "SERVICE", "technology": "Spring"}], "relationships": []}}
                """.formatted(name, library));
        }
        // Sokrates has an empty directory for notes, which comes before the findings
        Files.createDirectories(systems.resolve("shop/sokrates/findings"));
        Files.createDirectories(systems.resolve("bank/sokrates/findings"));
        Path findings = Files.createDirectories(systems.resolve("shop/sokrates/reports/ai-insights"));
        Files.writeString(findings.resolve("trivy.json"), """
            {"scanner": "trivy", "analyzed_at": "today", "summary": "Packages.", "findings": [
              {"id": "1", "group": "packages", "title": "Old library", "severity": "high", "evidence": []}]}
            """);
        PipedOutputStream input = new PipedOutputStream();
        System.setIn(new PipedInputStream(input));
        PipedInputStream output = new PipedInputStream(1 << 20);
        System.setOut(new PrintStream(new PipedOutputStream(output), true, StandardCharsets.UTF_8));
        CompletableFuture<Integer> server = CompletableFuture.supplyAsync(() ->
            new CommandLine(new DocArchitectCLI()).execute("mcp", "--systems", systems.toString()));
        BufferedReader answers = new BufferedReader(new InputStreamReader(output, StandardCharsets.UTF_8));
        ask(input, answers, "initialize", Map.of("protocolVersion", "2025-06-18", "capabilities", Map.of(),
            "clientInfo", Map.of("name", "test", "version", "1")));
        send(input, Map.of("jsonrpc", "2.0", "method", "notifications/initialized"));

        assertThat(call(input, answers, "list_systems", Map.of())).contains("Scanned systems (2)", "bank", "shop", "Spring");
        assertThat(call(input, answers, "search_systems", Map.of("text", "stripe")))
            .contains("## shop", "pom.xml:7", "A.java:3", "Not found in: bank");
        assertThat(call(input, answers, "architecture_overview", Map.of("system", "bank"))).contains("# bank", "paypal-core");
        assertThat(call(input, answers, "search_findings", Map.of("system", "shop"))).contains("Old library");
        assertThat(refusal(input, answers, "architecture_overview", Map.of())).contains("Give the name of a system", "bank, shop");
        assertThat(refusal(input, answers, "list_entities", Map.of("system", "../shop"))).contains("There is no system");
        assertThat(refusal(input, answers, "findings_overview", Map.of("system", "bank"))).contains("no findings of other tools");

        input.close();
        assertThat(server.get(20, TimeUnit.SECONDS)).isZero();
    }

    @Test
    void server_withoutProject_fails() {
        assertThat(run(new McpCommand(), directory.resolve("missing"))).isEqualTo(1);
        assertThat(new CommandLine(new DocArchitectCLI()).getSubcommands()).containsKey("mcp");
    }

    private String call(PipedOutputStream input, BufferedReader answers, String tool, Map<String, Object> arguments)
        throws IOException {
        JsonNode answer = ask(input, answers, "tools/call", Map.of("name", tool, "arguments", arguments));
        assertThat(answer.at("/result/isError").asBoolean()).as(answer.toString()).isFalse();
        return answer.at("/result/content/0/text").asText();
    }

    private String refusal(PipedOutputStream input, BufferedReader answers, String tool, Map<String, Object> arguments)
        throws IOException {
        JsonNode answer = ask(input, answers, "tools/call", Map.of("name", tool, "arguments", arguments));
        assertThat(answer.at("/result/isError").asBoolean()).as(answer.toString()).isTrue();
        return answer.at("/result/content/0/text").asText();
    }

    private JsonNode ask(PipedOutputStream input, BufferedReader answers, String method, Map<String, Object> parameters)
        throws IOException {
        send(input, Map.of("jsonrpc", "2.0", "id", ++id, "method", method, "params", parameters));
        JsonNode answer = JSON.readTree(answers.readLine());
        assertThat(answer.path("id").asInt()).isEqualTo(id);
        return answer;
    }

    private static void send(PipedOutputStream input, Map<String, Object> message) throws IOException {
        input.write((JSON.writeValueAsString(message) + "\n").getBytes(StandardCharsets.UTF_8));
        input.flush();
    }
}
