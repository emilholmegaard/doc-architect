package com.docarchitect.core.util;

import com.docarchitect.core.model.ApiEndpoint;
import com.docarchitect.core.model.ApiType;
import com.docarchitect.core.scanner.ScanResult;
import com.docarchitect.core.scanner.ScannerTestBase;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for {@link BlindSpots}.
 */
class BlindSpotsTest extends ScannerTestBase {

    private List<String> messages(Map<String, ScanResult> results) {
        return BlindSpots.messages(BlindSpots.find(results, context));
    }

    @Test
    void find_withUnknownLanguageAndFrameworks_namesThem() throws IOException {
        createFile("src/a.rs", "fn a() {}");
        createFile("src/b.rs", "fn b() {}");
        createFile("src/c.rs", "fn c() {}");
        createFile("web/users.controller.ts", "import { Controller } from '@nestjs/common';\n@Controller('users')\nclass A {}");
        createFile("infra/main.tf", "resource \"aws_s3_bucket\" \"b\" {}");

        assertThat(messages(Map.of())).containsExactly(
            "3 Rust files are not in the result. There is no scanner for Rust.",
            "NestJS (1 file): endpoints are not in the result, because there is no scanner for it.",
            "Terraform (1 file): resources are not in the result, because there is no scanner for it.");
    }

    @Test
    void find_withWebCode_warnsOnlyWithoutEndpoints() throws IOException {
        createFile("main.go", "package main\nimport \"github.com/gin-gonic/gin\"");
        ScanResult found = new ScanResult("go-http-router", true, List.of(), List.of(),
            List.of(new ApiEndpoint("main", ApiType.REST, "/", "GET", null, null, null, null)),
            List.of(), List.of(), List.of(), List.of(), List.of(), null);

        assertThat(messages(Map.of())).containsExactly("Go: 1 file looks like an API, but no endpoints were found.");
        assertThat(messages(Map.of("go-http-router", found))).isEmpty();
    }
}
