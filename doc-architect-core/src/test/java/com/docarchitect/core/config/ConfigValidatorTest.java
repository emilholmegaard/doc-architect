package com.docarchitect.core.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ConfigValidatorTest {

    @TempDir
    private Path tempDir;

    private List<String> validate(String yaml) throws IOException {
        Path file = Files.writeString(tempDir.resolve("docarchitect.yaml"), yaml);
        return ConfigValidator.validate(file, tempDir, Set.of("maven-dependencies"), Set.of("mermaid"));
    }

    @Test
    void validate_withValidConfiguration_returnsNoProblems() throws IOException {
        assertThat(validate("""
            project: {name: shop, version: "1"}
            repositories: [{name: main, path: .}]
            scanners:
              enabled: [maven-dependencies]
              groups: [java]
              config: {anything: true}
            generators: {default: mermaid}
            output: {layout: flat, openapi: {enabled: true}}
            """)).isEmpty();
    }

    @Test
    void validate_withMistakes_reportsEachOne() throws IOException {
        assertThat(validate("""
            projekt: x
            repositories: [{name: main, path: missing}, {name: remote, url: "https://example.com"}]
            scanners: {enabled: [rest-api], groups: [cobol]}
            generators: {enabled: [plantuml]}
            output: {layout: nested, json: {file: x}}
            """))
            .hasSize(9)
            .anyMatch(problem -> problem.contains("projekt"))
            .anyMatch(problem -> problem.contains("directory not found: missing"))
            .anyMatch(problem -> problem.contains("repositories.url"))
            .anyMatch(problem -> problem.contains("'remote' has no path"))
            .anyMatch(problem -> problem.contains("rest-api"))
            .anyMatch(problem -> problem.contains("cobol"))
            .anyMatch(problem -> problem.contains("plantuml"))
            .anyMatch(problem -> problem.contains("nested"))
            .anyMatch(problem -> problem.contains("output.json.file"));
    }

    @Test
    void validate_withUnreadableFile_reportsProblem() throws IOException {
        assertThat(validate("scanners: {mode: sometimes}")).hasSize(1);
        assertThat(validate("a: [")).hasSize(1);
        assertThat(validate("")).hasSize(1);
    }

    @Test
    void validate_checksGeneratorSettings() throws IOException {
        assertThat(validate("""
            generators:
              mermaid:
                externalNodes: {enabled: true, defaultName: Partner, nameFromPath: false}
                restEventFlows: {style: thick, includeHttpMethod: false}
                crudPatterns: {enabled: true, style: solid, showSelfLoops: false}
              markdown:
                crudPatterns: {enabled: false}
            """)).isEmpty();
        assertThat(validate("""
            generators:
              mermaid:
                externalNodes: false
                restEventFlows: {style: wavy, colour: red}
                crudPatterns: {enabled: "no"}
            """)).hasSize(4);
    }
}
