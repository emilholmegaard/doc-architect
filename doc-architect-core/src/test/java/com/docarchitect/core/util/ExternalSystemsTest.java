package com.docarchitect.core.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for {@link ExternalSystems}.
 */
class ExternalSystemsTest {

    @ParameterizedTest
    @CsvSource({"api.acme.com,acme.com", "API.Acme.co.uk,acme.co.uk", "acme.dk,acme.dk", "graph.microsoft.com,Microsoft Graph",
        "oauth2.googleapis.com,Google APIs", "api.github.com,GitHub"})
    void nameOf_withPublicHost_returnsProductOrDomain(String host, String name) {
        assertThat(ExternalSystems.nameOf(host)).contains(name);
    }

    @ParameterizedTest
    @ValueSource(strings = {"localhost", "127.0.0.1", "shop.test", "api.example.com", "yoursite.com", "www.w3.org", "schemas.xmlsoap.org",
        "developers.google.com", "db", "billing.shop.svc"})
    void nameOf_withOtherHost_returnsNothing(String host) {
        assertThat(ExternalSystems.nameOf(host)).isEmpty();
    }

    @Test
    void domain_withShortHost_returnsIt() {
        assertThat(ExternalSystems.domain("localhost")).isEqualTo("localhost");
    }
}
