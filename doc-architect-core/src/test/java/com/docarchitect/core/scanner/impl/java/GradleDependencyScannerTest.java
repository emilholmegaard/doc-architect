package com.docarchitect.core.scanner.impl.java;

import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScannerTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

class GradleDependencyScannerTest extends ScannerTestBase {

    private GradleDependencyScanner scanner;

    @BeforeEach
    void setUpScanner() {
        scanner = new GradleDependencyScanner();
    }

    @Test
    void scan_withModulesAndCatalog_recordsAllDependencies() throws IOException {
        createFile("gradle/libs.versions.toml", """
            [versions]
            jackson = "2.23.1"
            [libraries]
            jackson-databind = { module = "com.fasterxml.jackson.core:jackson-databind", version.ref = "jackson" }
            okhttp = "com.squareup.okhttp3:okhttp:5.0.0"
            [bundles]
            http = ["okhttp"]
            """);
        createFile("app/build.gradle.kts", """
            dependencies {
                implementation(project(":libs:core"))
                testImplementation(project(":testing"))
                implementation("org.springframework.boot:spring-boot-starter-web")
                implementation(libs.jackson.databind)
                implementation(libs.bundles.http)
            }
            """);
        createFile("libs/core/build.gradle", """
            dependencies {
                implementation 'org.slf4j:slf4j-api'
                api group: 'org.example', name: 'legacy', version: '1.0'
            }
            """);

        ScanResult result = scanner.scan(context);

        assertThat(result.relationships()).extracting(rel -> rel.sourceId() + ">" + rel.targetId())
            .containsExactly("app>core");
        assertThat(result.dependencies())
            .extracting(dep -> dep.sourceComponentId() + " " + dep.artifactId() + " " + dep.version())
            .containsExactlyInAnyOrder("app spring-boot-starter-web null", "app jackson-databind 2.23.1",
                "app okhttp 5.0.0", "core slf4j-api null", "core legacy 1.0");
    }
}
