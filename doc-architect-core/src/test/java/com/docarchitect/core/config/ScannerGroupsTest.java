package com.docarchitect.core.config;

import com.docarchitect.core.scanner.Scanner;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class ScannerGroupsTest {

    private final Set<String> scannerIds = ServiceLoader.load(Scanner.class).stream()
        .map(provider -> provider.get().getId())
        .collect(Collectors.toSet());

    @Test
    void groups_containExactlyTheAvailableScanners() {
        Set<String> grouped = ScannerGroups.GROUPS.values().stream().flatMap(List::stream).collect(Collectors.toSet());

        assertThat(grouped).isEqualTo(scannerIds);
    }

    @Test
    void scannerReference_documentsEveryScanner() throws IOException {
        String reference = Files.readString(Path.of("..", "docs", "scanners.md"));

        assertThat(scannerIds).allSatisfy(id -> assertThat(reference).contains("| `" + id + "` |"));
    }
}
