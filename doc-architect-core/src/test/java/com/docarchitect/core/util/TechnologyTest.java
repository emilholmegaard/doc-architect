package com.docarchitect.core.util;

import com.docarchitect.core.model.Dependency;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for {@link Technology} and {@link HostReferences}, which connect services of all technologies.
 */
class TechnologyTest {

    private static String library(String group, String artifact, String scope) {
        return Technology.ofLibrary(new Dependency("a", group, artifact, "1", scope, true)).map(Technology::name).orElse("none");
    }

    @ParameterizedTest
    @CsvSource({
        "org.postgresql, postgresql", "nuget, Npgsql.EntityFrameworkCore.PostgreSQL", "pypi, psycopg[binary]",
        "npm, pg", "github.com/lib, pq"
    })
    void ofLibrary_findsTheSameDatabaseInEveryLanguage(String group, String artifact) {
        assertThat(library(group, artifact, "compile")).isEqualTo("PostgreSQL");
    }

    @Test
    void ofLibrary_ignoresTests() {
        assertThat(library("org.postgresql", "postgresql", "test")).isEqualTo("none");
        assertThat(library("org.testcontainers", "kafka", "compile")).isEqualTo("none");
    }

    @Test
    void ofImage_ignoresRegistryAndTag() {
        assertThat(Technology.ofImage("registry.example.com:5000/library/postgres:17-alpine@sha256:abc"))
            .contains(new Technology("PostgreSQL", com.docarchitect.core.model.ComponentType.DATABASE));
        assertThat(Technology.ofImage("shop/orders:1")).isEmpty();
        assertThat(Technology.isTool("grafana/grafana:12")).isTrue();
    }

    @Test
    void mentions_onlyCountsHosts() {
        assertThat(HostReferences.mentions("url: http://orders/api", "orders")).isTrue();
        assertThat(HostReferences.mentions("amqp://user:pass@orders:5672", "orders")).isTrue();
        assertThat(HostReferences.mentions("Server=orders;Database=x", "orders")).isTrue();
        assertThat(HostReferences.mentions("topic: orders", "orders")).isFalse();
        assertThat(HostReferences.mentions("url: http://orders-old/api", "orders")).isFalse();
        assertThat(HostReferences.mentions("cors.origin: http://orders", "orders")).isFalse();
    }

    @Test
    void ports_separatesOwnFromOthers() {
        String yaml = "server:\n  port: ${PORT:8081}\nbilling: http://localhost:8082\nswagger: http://localhost:8083\n";
        assertThat(HostReferences.ownPorts(yaml)).isEqualTo(Set.of(8081));
        assertThat(HostReferences.localPorts(yaml)).isEqualTo(Set.of(8082));
        String launch = "{\"applicationUrl\": \"https://localhost:5001;http://localhost:5000\", \"Api\": \"http://localhost:6000\"}";
        assertThat(HostReferences.ownPorts(launch)).isEqualTo(Set.of(5000, 5001));
        assertThat(HostReferences.localPorts(launch)).isEqualTo(Set.of(6000));
        assertThat(HostReferences.localPorts("{\"AllowedOrigins\": [\n\"http://localhost:8080\"\n]}")).isEmpty();
    }
}
